package cn.infocenter.gov;

import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsAuditor;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.GovCalcParam;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.entity.TicketApprover;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.ApproverStatus;
import cn.infocenter.domain.enums.AuditorKind;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.domain.enums.StmtClass;
import cn.infocenter.domain.enums.TicketBizType;
import cn.infocenter.domain.enums.TicketStatus;
import cn.infocenter.domain.enums.UserStatus;
import cn.infocenter.mapper.DsAuditorMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.GovCalcParamMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.mapper.TicketApproverMapper;
import cn.infocenter.mapper.TicketMapper;
import cn.infocenter.security.LoginUser;
import cn.infocenter.ticket.TicketService;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 计算参数台账服务（V22 · 口径台账模块之二）。
 *
 * <p>与 {@link GovMetricService}（指标口径）同构但<b>相互独立</b>：不做 metric_id 从属、
 * 不级联、不推 OpenMetadata（无 OM 同步状态字段）。
 *
 * <p><b>写操作链路</b>（与指标口径 V16 交叉审核完全同构）：
 * <ol>
 *   <li>提交：归一化 + 校验 + 参数名查重 → 建 {@code biz_type='CALC_PARAM'} 工单
 *       （payload 存 op + before/after/target 全量快照）→ 写审计 SUBMIT；</li>
 *   <li>会签全通过（TicketService.tryFinishApproval 钩子）：幂等自动落库 + 留审计
 *       CALC_PARAM_CREATE/CHANGE/DELETE；</li>
 *   <li>驳回 / 跳过数据不变；CALC_PARAM 工单无执行环节（execute 返回 40902）。</li>
 * </ol>
 *
 * <p>审核人复用平台级口径审核池（ds_id=0, kind=CALIBER），不另建池子。
 */
@Service
public class GovCalcParamService {

    private static final Logger log = LoggerFactory.getLogger(GovCalcParamService.class);
    private static final DateTimeFormatter TICKET_NO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final GovCalcParamMapper calcParamMapper;
    private final DsDatasourceMapper dsMapper;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final DsAuditorMapper dsAuditorMapper;
    private final TicketMapper ticketMapper;
    private final TicketApproverMapper approverMapper;
    private final SysUserMapper userMapper;
    private final TicketService ticketService;

    public GovCalcParamService(GovCalcParamMapper calcParamMapper,
                               DsDatasourceMapper dsMapper,
                               AuditService auditService,
                               ObjectMapper objectMapper,
                               DsAuditorMapper dsAuditorMapper,
                               TicketMapper ticketMapper,
                               TicketApproverMapper approverMapper,
                               SysUserMapper userMapper,
                               TicketService ticketService) {
        this.calcParamMapper = calcParamMapper;
        this.dsMapper = dsMapper;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.dsAuditorMapper = dsAuditorMapper;
        this.ticketMapper = ticketMapper;
        this.approverMapper = approverMapper;
        this.userMapper = userMapper;
        this.ticketService = ticketService;
    }

    // ==================================================================
    // §1 检索
    // ==================================================================

    public PageResult<GovCalcParam> list(String owner, String executor, String keyword,
                                         int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<GovCalcParam> rows = calcParamMapper.selectPage(blankToNull(owner), blankToNull(executor),
                blankToNull(keyword), (p - 1) * s, s);
        long total = calcParamMapper.countPage(blankToNull(owner), blankToNull(executor), blankToNull(keyword));
        return PageResult.of(rows, total, p, s);
    }

    public GovCalcParam detail(Long id) {
        return requireRow(id);
    }

    /**
     * 口径审核人候选：平台级口径审核池（ds_id=0, kind=CALIBER, is_active=1）
     * 的在职在用成员（与 GovMetricService.listCaliberAuditors 同构）。
     */
    public List<SysUser> listCaliberAuditors() {
        List<DsAuditor> pool = dsAuditorMapper.selectActivePlatformPool(AuditorKind.CALIBER.name());
        if (pool.isEmpty()) {
            return List.of();
        }
        List<SysUser> users = new ArrayList<>();
        for (DsAuditor a : pool) {
            SysUser u = userMapper.selectById(a.getUserId());
            if (u != null && u.getStatus() == UserStatus.ACTIVE) {
                users.add(u);
            }
        }
        return users;
    }

    // ==================================================================
    // §2 写操作：提交审核工单（不直接落库）
    // ==================================================================

    /** 提交「新增计算参数」审核工单 */
    @Transactional
    public TicketView applyCreate(LoginUser me, GovCalcParam req, List<Long> auditorUserIds) {
        if (req == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "参数内容不能为空（请求体需为 {param:{...}, auditorUserIds:[]}）");
        }
        validate(req);
        if (calcParamMapper.selectByName(req.getParamName().trim()) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "参数已存在：" + req.getParamName().trim());
        }
        GovCalcParam normalized = normalize(req, null);
        return createCalcParamTicket(me, "CREATE", null, normalized, auditorUserIds);
    }

    /** 提交「修改计算参数」审核工单（before = 当前值，target = 修改后全量值） */
    @Transactional
    public TicketView applyUpdate(LoginUser me, Long id, GovCalcParam req, List<Long> auditorUserIds) {
        GovCalcParam before = requireRow(id);
        if (req == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "参数内容不能为空（请求体需为 {param:{...}, auditorUserIds:[]}）");
        }
        validate(req);
        GovCalcParam byName = calcParamMapper.selectByName(req.getParamName().trim());
        if (byName != null && !byName.getId().equals(id)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "参数已存在：" + req.getParamName().trim());
        }
        GovCalcParam normalized = normalize(req, id);
        return createCalcParamTicket(me, "UPDATE", before, normalized, auditorUserIds);
    }

    /** 提交「删除计算参数」审核工单（快照 = 当前值） */
    @Transactional
    public TicketView applyDelete(LoginUser me, Long id, List<Long> auditorUserIds) {
        GovCalcParam before = requireRow(id);
        return createCalcParamTicket(me, "DELETE", before, before, auditorUserIds);
    }

    /**
     * 建 CALC_PARAM 审核工单。审核人须全部在平台级口径审核池（ds_id=0, kind=CALIBER, is_active=1）；
     * 通过后由 {@link #applyApprovedTicket} 自动落库。
     */
    private TicketView createCalcParamTicket(LoginUser me, String op, GovCalcParam before, GovCalcParam target,
                                             List<Long> auditorUserIds) {
        if (auditorUserIds == null || auditorUserIds.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请至少勾选 1 名审核人（须在口径审核池中）");
        }
        List<Long> picked = auditorUserIds.stream().distinct().toList();
        for (Long uid : picked) {
            if (uid.equals(me.userId())) {
                throw new BizException(ErrorCode.INVALID_PARAM, "不能勾选自己作为审核人");
            }
            if (dsAuditorMapper.selectPlatformPoolMember(AuditorKind.CALIBER.name(), uid) == null) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "审核人 " + uid + " 不在口径审核池中，请联系管理员在「审核人配置」添加");
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("op", op);
        payload.put("paramId", target.getId());
        payload.put("paramName", target.getParamName());
        payload.put("paramTitle", target.getTitle());
        // before / deleteSnapshot 用全量快照：审计页要做字段级「变更前 → 变更后」对比
        payload.put("before", before == null ? null : fullSnapshot(before));
        payload.put("after", op.equals("DELETE") ? null : extraOf(target));
        if (op.equals("DELETE")) {
            payload.put("deleteSnapshot", fullSnapshot(target));
        }
        if (!op.equals("DELETE")) {
            payload.put("target", fullSnapshot(target));
        }

        String title = switch (op) {
            case "CREATE" -> "计算参数审核：新增参数「" + target.getParamName() + "」";
            case "UPDATE" -> "计算参数审核：修改参数「" + target.getParamName() + "」";
            default -> "计算参数审核：删除参数「" + target.getParamName() + "」";
        };

        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.CALC_PARAM)
                .dsId(target.getDsId())
                .dsNameSnapshot(null)
                .title(title)
                .reason("计算参数交叉审核（" + op + "）")
                .status(TicketStatus.DRAFT)
                .stmtClass(StmtClass.READ_ONLY)
                .minApprovers(1)
                .requireOwner(false)
                .approverCount(picked.size())
                .approvedCount(0)
                .rejectedCount(0)
                .opsPayload(toJson(payload))
                .createdBy(me.userId())
                .build();
        ticketMapper.insert(t);

        Map<Long, SysUser> userMap = loadUsers(picked);
        int seq = 0;
        for (Long uid : picked) {
            seq++;
            SysUser u = userMap.get(uid);
            approverMapper.insert(TicketApprover.builder()
                    .ticketId(t.getId())
                    .userId(uid)
                    .userNameSnapshot(u == null ? null : u.getName())
                    .deptNameSnapshot(u == null ? null : u.getDeptName())
                    .auditorKind(AuditorKind.CALIBER)
                    .seqNo(seq)
                    .status(ApproverStatus.PENDING)
                    .build());
        }
        ticketMapper.markSubmitted(t.getId());

        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.SUBMIT,
                TicketStatus.DRAFT, TicketStatus.PENDING,
                me.userId(), me.name(), me.deptName(), operatorRoleOf(me),
                title + "，勾选 " + picked.size() + " 名口径审核人");
        return ticketService.toViewPublic(fresh);
    }

    /**
     * CALC_PARAM 工单会签全通过（TicketService.tryFinishApproval 钩子）：
     * 按 payload 自动落库 / 删除 + 留审计。幂等。不推 OM。
     */
    @Transactional
    public void applyApprovedTicket(Ticket t) {
        if (t == null || t.getBizType() != TicketBizType.CALC_PARAM) {
            return;
        }
        Map<String, Object> payload = readPayload(t.getOpsPayload());
        String op = String.valueOf(payload.get("op"));
        Long paramId = payload.get("paramId") == null ? null : Long.valueOf(String.valueOf(payload.get("paramId")));
        Map<String, Object> targetMap = (Map<String, Object>) payload.get("target");

        switch (op) {
            case "CREATE" -> {
                if (targetMap == null) return;
                GovCalcParam row = fromSnapshot(targetMap);
                if (calcParamMapper.selectByName(row.getParamName()) != null) {
                    return; // 幂等：已存在（重复触发）跳过
                }
                calcParamMapper.insert(row);
                // ⚠️ recordConfig 参数顺序：…, fromValue, toValue, detail, extra, operator
                auditService.recordConfig(AuditCategory.DATASOURCE, "CALC_PARAM_CREATE", AuditBizType.CALC_PARAM,
                        row.getId(), row.getParamName(), row.getDsId(), null,
                        null, row.getTitle(),
                        "计算参数审核通过（工单 " + t.getTicketNo() + "），自动落库：" + toJson(extraOf(row)), null, null);
            }
            case "UPDATE" -> {
                if (targetMap == null || paramId == null) return;
                GovCalcParam before = calcParamMapper.selectById(paramId);
                if (before == null) {
                    return; // 已被删，跳过
                }
                GovCalcParam row = fromSnapshot(targetMap);
                row.setId(paramId);
                calcParamMapper.update(row);
                auditService.recordConfig(AuditCategory.DATASOURCE, "CALC_PARAM_CHANGE", AuditBizType.CALC_PARAM,
                        paramId, row.getParamName(), row.getDsId(), null,
                        before.getTitle(), row.getTitle(),
                        "计算参数审核通过（工单 " + t.getTicketNo() + "），自动更新：{from="
                                + toJson(extraOf(before)) + ", to=" + toJson(extraOf(row)) + "}", null, null);
            }
            case "DELETE" -> {
                if (paramId == null) return;
                GovCalcParam before = calcParamMapper.selectById(paramId);
                if (before == null) {
                    return; // 幂等：已删
                }
                calcParamMapper.deleteById(paramId);
                auditService.recordConfig(AuditCategory.DATASOURCE, "CALC_PARAM_DELETE", AuditBizType.CALC_PARAM,
                        paramId, before.getParamName(), before.getDsId(), null,
                        before.getTitle(), "DELETED",
                        "计算参数审核通过（工单 " + t.getTicketNo() + "），自动删除：" + toJson(extraOf(before)), null, null);
            }
            default -> { /* 未知操作不落库 */ }
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 写入校验：标题/参数名必填限长；数据源可空、传了须存在未删 */
    private void validate(GovCalcParam m) {
        if (m.getTitle() == null || m.getTitle().isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "标题不能为空");
        }
        if (m.getTitle().trim().length() > 200) {
            throw new BizException(ErrorCode.INVALID_PARAM, "标题不能超过 200 字");
        }
        if (m.getParamName() == null || m.getParamName().isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "参数名不能为空");
        }
        if (m.getParamName().trim().length() > 200) {
            throw new BizException(ErrorCode.INVALID_PARAM, "参数名不能超过 200 字");
        }
        if (m.getDsId() != null) {
            DsDatasource ds = dsMapper.selectById(m.getDsId());
            if (ds == null || ds.getDeletedAt() != null) {
                throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + m.getDsId());
            }
        }
    }

    private GovCalcParam requireRow(Long id) {
        GovCalcParam row = calcParamMapper.selectById(id);
        if (row == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "计算参数不存在：" + id);
        }
        return row;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** 提交前归一化：表名小写、标题/参数名 trim */
    private GovCalcParam normalize(GovCalcParam req, Long selfId) {
        return new GovCalcParam(
                selfId,
                trimToNull(req.getTitle()),
                req.getParamName().trim(),
                trimToNull(req.getBizScene()),
                trimToNull(req.getBizDesc()),
                trimToNull(req.getRequester()),
                trimToNull(req.getOwner()),
                trimToNull(req.getExecutor()),
                req.getDsId(),
                trimToNull(req.getStorageLocation()),
                trimToNull(req.getDbName()),
                trimToNullLower(req.getTableName()),
                trimToNull(req.getParamField()),
                trimToNull(req.getFormula()),
                null, null, null);
    }

    /** 完整目标值快照（工单 payload 用：通过后据此自动落库） */
    private Map<String, Object> fullSnapshot(GovCalcParam m) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("title", m.getTitle());
        map.put("paramName", m.getParamName());
        map.put("bizScene", m.getBizScene());
        map.put("bizDesc", m.getBizDesc());
        map.put("requester", m.getRequester());
        map.put("owner", m.getOwner());
        map.put("executor", m.getExecutor());
        map.put("dsId", m.getDsId());
        map.put("storageLocation", m.getStorageLocation());
        map.put("dbName", m.getDbName());
        map.put("tableName", m.getTableName());
        map.put("paramField", m.getParamField());
        map.put("formula", m.getFormula());
        return map;
    }

    /** payload 快照 → 实体（自动落库用；id 由调用方补） */
    @SuppressWarnings("unchecked")
    private GovCalcParam fromSnapshot(Map<String, Object> map) {
        return new GovCalcParam(
                null,
                str(map.get("title")),
                str(map.get("paramName")),
                str(map.get("bizScene")),
                str(map.get("bizDesc")),
                str(map.get("requester")),
                str(map.get("owner")),
                str(map.get("executor")),
                longOrNull(map.get("dsId")),
                str(map.get("storageLocation")),
                str(map.get("dbName")),
                str(map.get("tableName")),
                str(map.get("paramField")),
                str(map.get("formula")),
                null, null, null);
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static Long longOrNull(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String trimToNullLower(String s) {
        return s == null || s.isBlank() ? null : s.trim().toLowerCase();
    }

    // ------------------------------------------------------------------
    // 工单基建（与 GovMetricService 同构，本服务自持最小实现）
    // ------------------------------------------------------------------

    private String nextTicketNo() {
        String prefix = "T" + java.time.LocalDate.now().format(TICKET_NO_DATE);
        for (int attempt = 0; attempt < 5; attempt++) {
            long n = ticketMapper.selectCountByNoPrefix(prefix);
            String candidate = prefix + String.format("%06d", n + 1 + attempt);
            if (ticketMapper.selectByNo(candidate) == null) {
                return candidate;
            }
        }
        return prefix + String.format("%06d", System.nanoTime() % 1_000_000);
    }

    private Map<Long, SysUser> loadUsers(List<Long> ids) {
        Map<Long, SysUser> map = new LinkedHashMap<>();
        for (Long uid : ids) {
            map.put(uid, userMapper.selectById(uid));
        }
        return map;
    }

    private static OperatorRole operatorRoleOf(LoginUser user) {
        if (user.hasPerm(cn.infocenter.security.ClientPerms.USERMGR)
                || user.hasPerm(cn.infocenter.security.ClientPerms.CFG)) {
            return OperatorRole.ADMIN;
        }
        if (user.hasPerm(cn.infocenter.security.ClientPerms.APPROVE)) {
            return OperatorRole.AUDITOR;
        }
        return OperatorRole.USER;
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

    /** 审计 extra：关键字段摘要（变更前后对比用） */
    private Map<String, Object> extraOf(GovCalcParam m) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("title", m.getTitle());
        map.put("paramName", m.getParamName());
        map.put("bizScene", m.getBizScene());
        map.put("bizDesc", m.getBizDesc());
        map.put("requester", m.getRequester());
        map.put("owner", m.getOwner());
        map.put("executor", m.getExecutor());
        map.put("dsId", m.getDsId());
        map.put("storageLocation", m.getStorageLocation());
        map.put("dbName", m.getDbName());
        map.put("tableName", m.getTableName());
        map.put("paramField", m.getParamField());
        map.put("formula", m.getFormula());
        return map;
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }
}
