package cn.infocenter.ticket;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.common.web.ClientIp;
import cn.infocenter.domain.entity.OpsOperationLog;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.mapper.OpsOperationLogMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import cn.infocenter.ticket.dto.TicketRequests.OpsApplyRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维操作报备（需求 10 · 运维审计，V14）。
 *
 * <p>链路：运维人员（USER）{@code POST /apply} 提交申请 → 生成
 * {@code biz_type='OPS'} 工单（复用 ticket / ticket_approver 会签状态机，固定
 * minApprovers=1）→ 审核人从全平台持 {@code opsaudit} 权限者中勾选 →
 * 会签全通过时由 {@link OpsAuditService#materializeIfOps} 物化留痕。
 *
 * <p>契约见 {@code doc/db_design/08-运维审计与口径审计域.md} §1.3。
 */
@RestController
@RequestMapping("/api/v1/ops-audit")
public class OpsAuditController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final OpsAuditService opsAuditService;
    private final TicketService ticketService;
    private final OpsOperationLogMapper opsLogMapper;
    private final ObjectMapper objectMapper;

    public OpsAuditController(OpsAuditService opsAuditService,
                              TicketService ticketService,
                              OpsOperationLogMapper opsLogMapper,
                              ObjectMapper objectMapper) {
        this.opsAuditService = opsAuditService;
        this.ticketService = ticketService;
        this.opsLogMapper = opsLogMapper;
        this.objectMapper = objectMapper;
    }

    /** 提交运维操作报备申请（USER 即可，审核人须持 opsaudit） */
    @PostMapping("/apply")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> apply(@Valid @RequestBody OpsApplyRequest req,
                                         HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.submitOpsApply(me, req, ClientIp.of(request)));
    }

    /** 审核人候选：全平台持 opsaudit 权限的用户（在职在用） */
    @GetMapping("/auditors")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<List<Map<String, Object>>> auditors() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (SysUser u : opsAuditService.listOpsAuditors()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", u.getId());
            m.put("username", u.getUsername());
            m.put("name", u.getName());
            m.put("deptName", u.getDeptName());
            items.add(m);
        }
        return ApiResponse.ok(items);
    }

    /**
     * 留痕清单（分页）。持 {@code opsaudit} 可见全部；否则强制只看本人申请。
     */
    /**
     * 留痕清单（分页）。
     *
     * <p>进入权限：{@code audit}（审计日志查询）<b>或</b> {@code opsaudit}（运维审计）任一即可——
     * 只配了「运维人员 / 数据库人员」这类 opsaudit 角色的账号，本来就该能看到本模块，
     * 此前强制要求 audit 会导致「给了 opsaudit 却看不到菜单」的配置困惑。
     * 可见性仍由 opsaudit 二次收敛：持 opsaudit 可见全部，否则强制只看本人。
     */
    @GetMapping
    public ApiResponse<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) Long dsId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String startTime,
            @RequestParam(required = false) String endTime,
            @RequestParam(defaultValue = "all") String scope,
            @Min(1) @RequestParam(defaultValue = "1") int page,
            @Min(1) @Max(200) @RequestParam(defaultValue = "20") int size) {
        LoginUser me = CurrentUserHolder.require();
        if (!me.hasPerm(ClientPerms.AUDIT) && !me.hasPerm(ClientPerms.OPSAUDIT)) {
            throw new BizException(ErrorCode.PERM_DENIED,
                    "没有该操作的权限（需要：审计日志查询 或 运维审计）");
        }
        boolean mine = "mine".equals(scope) || !me.hasPerm(ClientPerms.OPSAUDIT);
        Long userId = mine ? me.userId() : null;
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<OpsOperationLog> rows = opsLogMapper.selectPage(dsId, userId, keyword, startTime, endTime,
                (p - 1) * s, s);
        long total = opsLogMapper.countPage(dsId, userId, keyword, startTime, endTime);
        return ApiResponse.ok(PageResult.of(rows.stream().map(this::toItem).toList(), total, p, s));
    }

    /** 留痕详情（审批快照内嵌；来源工单流转时间线走既有 /tickets/{no}/flow） */
    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable Long id) {
        LoginUser me = CurrentUserHolder.require();
        if (!me.hasPerm(ClientPerms.AUDIT) && !me.hasPerm(ClientPerms.OPSAUDIT)) {
            throw new BizException(ErrorCode.PERM_DENIED,
                    "没有该操作的权限（需要：审计日志查询 或 运维审计）");
        }
        OpsOperationLog log = opsLogMapper.selectById(id);
        if (log == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "运维操作留痕不存在：" + id);
        }
        if (!me.hasPerm(ClientPerms.OPSAUDIT) && !me.userId().equals(log.getUserId())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有申请人或持运维审计权限者可查看");
        }
        return ApiResponse.ok(toItem(log));
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private Map<String, Object> toItem(OpsOperationLog log) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", log.getId());
        m.put("ticketId", log.getTicketId());
        m.put("ticketNo", log.getTicketNo());
        m.put("opTitle", log.getOpTitle());
        m.put("opDesc", log.getOpDesc());
        m.put("opSql", log.getOpSql());
        m.put("dsId", log.getDsId());
        m.put("dsName", log.getDsName());
        m.put("opTime", fmt(log.getOpTime()));
        m.put("relatedTickets", log.getRelatedTickets());
        m.put("approvers", readSnapshot(log.getApproversSnapshot()));
        m.put("userId", log.getUserId());
        m.put("userName", log.getUserName());
        m.put("deptName", log.getDeptName());
        m.put("ip", log.getIp());
        m.put("remark", log.getRemark());
        m.put("createdAt", fmt(log.getCreatedAt()));
        return m;
    }

    /** 审批快照 JSON → 列表（解析失败回退原始字符串，不抛 500） */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readSnapshot(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, List.class);
        } catch (Exception e) {
            return List.of(Map.of("raw", json));
        }
    }

    private static String fmt(java.time.LocalDateTime t) {
        return t == null ? null : t.format(TS);
    }
}
