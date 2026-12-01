package cn.infocenter.ticket;

import cn.infocenter.domain.entity.OpsOperationLog;
import cn.infocenter.domain.entity.SysRole;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.entity.TicketApprover;
import cn.infocenter.domain.enums.TicketBizType;
import cn.infocenter.mapper.OpsOperationLogMapper;
import cn.infocenter.mapper.SysRolePermissionMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.mapper.SysUserRoleMapper;
import cn.infocenter.mapper.TicketApproverMapper;
import cn.infocenter.security.ClientPerms;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维操作报备支撑服务（需求 10 · 运维审计，V14）。
 *
 * <p>职责边界（提交主流程在 {@link TicketService#submitOpsApply}）：
 * <ul>
 *   <li>审核人资格判定：{@link #holdsOpsAuditPerm}（查库判他人，不能拿登录人令牌判别人）；</li>
 *   <li>审核人候选：{@link #listOpsAuditors}（全平台持 opsaudit 者，不按库配池——
 *       操作内容凭自然语言描述，很多定位不到具体库）；</li>
 *   <li>物化钩子：{@link #materializeIfOps}（OPS 工单会签全通过时由 TicketService 调用，
 *       把申请内容 + 审批快照归档为 {@code ops_operation_log}，幂等）。</li>
 * </ul>
 */
@Service
public class OpsAuditService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysRolePermissionMapper rolePermMapper;
    private final OpsOperationLogMapper opsLogMapper;
    private final TicketApproverMapper approverMapper;
    private final ObjectMapper objectMapper;

    public OpsAuditService(SysUserMapper userMapper,
                           SysUserRoleMapper userRoleMapper,
                           SysRolePermissionMapper rolePermMapper,
                           OpsOperationLogMapper opsLogMapper,
                           TicketApproverMapper approverMapper,
                           ObjectMapper objectMapper) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.rolePermMapper = rolePermMapper;
        this.opsLogMapper = opsLogMapper;
        this.approverMapper = approverMapper;
        this.objectMapper = objectMapper;
    }

    // ==================================================================
    // §1 审核人
    // ==================================================================

    /** 全平台持 opsaudit 权限的用户（在职在用），供申请时勾选审核人 */
    public List<SysUser> listOpsAuditors() {
        return opsLogMapper.selectUsersByPerm(ClientPerms.OPSAUDIT);
    }

    /** 某用户是否持有 opsaudit 权限（查库判定；ADMIN 恒有，与 RolePerms 口径一致） */
    public boolean holdsOpsAuditPerm(Long userId) {
        SysUser u = userMapper.selectById(userId);
        if (u == null) {
            return false;
        }
        List<SysRole> roles = userRoleMapper.selectRolesByUserId(userId);
        if (roles == null || roles.isEmpty()) {
            return false;
        }
        List<String> roleCodes = roles.stream().map(SysRole::getRoleCode).toList();
        if (roleCodes.contains("ADMIN")) {
            return true;
        }
        List<String> perms = rolePermMapper.selectPermCodesByRoleCodes(roleCodes);
        return perms != null && perms.contains(ClientPerms.OPSAUDIT);
    }

    // ==================================================================
    // §2 物化钩子（OPS 工单会签全通过时由 TicketService 调用）
    // ==================================================================

    /**
     * OPS 工单审批通过：把申请内容（ops_payload）+ 审批快照归档为
     * {@code ops_operation_log} 一行。幂等（同工单已物化则跳过）。
     * 非 OPS 工单直接返回。
     */
    @Transactional
    public void materializeIfOps(Ticket t) {
        if (t == null || t.getBizType() != TicketBizType.OPS) {
            return;
        }
        if (opsLogMapper.selectByTicketId(t.getId()) != null) {
            return; // 幂等：重复触发（并发审批/恢复任务）不重复归档
        }
        List<TicketApprover> approvers = approverMapper.selectByTicketId(t.getId());

        // 申请人快照：归档时补齐（ops_operation_log 的申请人/部门/ip 是审计检索维度）
        SysUser applicant = userMapper.selectById(t.getCreatedBy());
        Map<String, Object> payload = readPayload(t.getOpsPayload());
        OpsOperationLog log = OpsOperationLog.builder()
                .ticketId(t.getId())
                .ticketNo(t.getTicketNo())
                .opTitle(str(payload.get("opTitle"), t.getTitle()))
                .opDesc(str(payload.get("opDesc"), t.getReason()))
                .opSql(strOrNull(payload.get("opSql")))
                .dsId(t.getDsId())
                .dsName(t.getDsNameSnapshot())
                .opTime(parseTimeOrNull((String) payload.get("opTime")))
                .relatedTickets(strOrNull(payload.get("relatedTickets")))
                .approversSnapshot(approverSnapshot(approvers))
                .userId(t.getCreatedBy())
                .userName(applicant == null ? null : applicant.getName())
                .deptName(applicant == null ? null : applicant.getDeptName())
                .ip(strOrNull(payload.get("ip")))
                .build();
        opsLogMapper.insert(log);
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 审批快照：把 ticket_approver 压成 [{userId,userName,kind,opinion,actedAt}] */
    private String approverSnapshot(List<TicketApprover> approvers) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (TicketApprover a : approvers) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", a.getUserId());
            m.put("userName", a.getUserNameSnapshot());
            m.put("kind", a.getAuditorKind() == null ? null : a.getAuditorKind().name());
            m.put("opinion", a.getOpinion());
            m.put("actedAt", a.getActedAt() == null ? null : a.getActedAt().format(TS));
            list.add(m);
        }
        return toJson(list);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readPayload(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String str(Object v, String fallback) {
        return v == null || String.valueOf(v).isBlank() ? fallback : String.valueOf(v);
    }

    private static String strOrNull(Object v) {
        return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v);
    }

    private static LocalDateTime parseTimeOrNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.trim(), TS);
        } catch (Exception e) {
            return null; // 历史数据格式异常时容忍，不阻断归档
        }
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }
}
