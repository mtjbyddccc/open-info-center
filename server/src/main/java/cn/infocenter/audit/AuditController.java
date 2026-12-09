package cn.infocenter.audit;

import cn.infocenter.audit.dto.AuditQueryParam;
import cn.infocenter.audit.dto.AuditReportRequests.BatchQueryLogReport;
import cn.infocenter.audit.dto.AuditReportRequests.BatchReportResult;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.common.web.ClientIp;
import cn.infocenter.domain.entity.AuditChangeLog;
import cn.infocenter.domain.entity.AuditExportLog;
import cn.infocenter.domain.entity.AuditQueryLog;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.entity.TicketSql;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.TicketBizType;
import cn.infocenter.mapper.AuditChangeLogMapper;
import cn.infocenter.mapper.AuditExportLogMapper;
import cn.infocenter.mapper.AuditQueryLogMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.TicketMapper;
import cn.infocenter.mapper.TicketSqlMapper;
import cn.infocenter.query.QueryExportService;
import cn.infocenter.query.dto.QueryRequests.AuditExportLogReport;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 审计检索（契约见 `server/api/04-audit.md`）。
 *
 * <p><b>append-only 语义</b>：本类只提供 SELECT，审计三表没有任何 UPDATE / DELETE 通道。
 * 数据库侧的账号权限也应收紧到「审计表仅 INSERT / SELECT」——
 * 应用层不写 UPDATE/DELETE 只是一半，另一半靠 DB 账号权限。
 *
 * <p><b>快照语义</b>：返回的 {@code userName / deptName / dsName} 都是<b>事件发生当时</b>
 * 的快照，不是实时关联查出来的 —— 用户改名换部门后历史不失真。
 *
 * <p>时间字段：{@code eventTime} 是行为真正发生的时间；{@code createdAt} 是入库时间。
 * 断网补报时两者可差数小时，检索默认按 {@code eventTime} 排序。
 */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter INPUT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 200;

    private final AuditQueryLogMapper queryLogMapper;
    private final AuditChangeLogMapper changeLogMapper;
    private final AuditExportLogMapper exportLogMapper;
    private final AuditBatchService batchService;
    private final QueryExportService queryExportService;
    private final DsDatasourceMapper dsMapper;
    private final TicketSqlMapper ticketSqlMapper;
    private final TicketMapper ticketMapper;
    private final ObjectMapper objectMapper;

    public AuditController(AuditQueryLogMapper queryLogMapper,
                           AuditChangeLogMapper changeLogMapper,
                           AuditExportLogMapper exportLogMapper,
                           AuditBatchService batchService,
                           QueryExportService queryExportService,
                           DsDatasourceMapper dsMapper,
                           TicketSqlMapper ticketSqlMapper,
                           TicketMapper ticketMapper,
                           ObjectMapper objectMapper) {
        this.queryLogMapper = queryLogMapper;
        this.changeLogMapper = changeLogMapper;
        this.exportLogMapper = exportLogMapper;
        this.batchService = batchService;
        this.queryExportService = queryExportService;
        this.dsMapper = dsMapper;
        this.ticketSqlMapper = ticketSqlMapper;
        this.ticketMapper = ticketMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 审计检索页「人员」筛选下拉的可选人员（§2 辅助接口）。
     *
     * <p>取三张审计表里<b>实际出现过</b>的操作人，而不是 sys_user 全量：
     * 审计员只有 {@code AUDIT} 权限、拿不到用户列表接口；而且把从没产生过审计事件的人
     * 列进筛选下拉，只会让人翻半天找不到目标。
     *
     * <p>姓名 / 部门是事件发生时的快照聚合值，与日志列表口径一致。
     */
    @GetMapping("/users")
    @RequiresPerm(ClientPerms.AUDIT)
    public ApiResponse<List<Map<String, Object>>> auditUsers() {
        return ApiResponse.ok(changeLogMapper.selectDistinctUsers());
    }

    /**
     * 审计检索页「数据库 → 表」二级联动下拉的候选集。
     *
     * <p>返回审计日志里<b>实际出现过</b>的 {@code dsId / dsName / tableName} 组合，
     * 前端按 {@code dsId} 分组做两级联动。附带 {@code dsTier} 供一级下拉显示分级色标。
     *
     * <p>为什么不用 {@code /datasources/{id}/tables}：审计员只有 {@code AUDIT} 权限，
     * 那个接口要 {@code WB}；而且找出「从没被查过的表」来筛日志本来就没意义。
     */
    @GetMapping("/tables")
    @RequiresPerm(ClientPerms.AUDIT)
    public ApiResponse<List<Map<String, Object>>> auditTables() {
        List<Map<String, Object>> rows = changeLogMapper.selectDistinctTables();
        List<Long> dsIds = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Object v = r.get("dsId");
            if (v instanceof Number n) {
                dsIds.add(n.longValue());
            }
        }
        Map<Long, String> tiers = tiersOf(dsIds);
        for (Map<String, Object> r : rows) {
            Object v = r.get("dsId");
            r.put("dsTier", v instanceof Number n ? tiers.get(n.longValue()) : null);
        }
        return ApiResponse.ok(rows);
    }

    /**
     * 查询日志检索（§2.1）。
     */
    @GetMapping("/query-logs")
    @RequiresPerm(ClientPerms.AUDIT)
    public ApiResponse<PageResult<Map<String, Object>>> queryLogs(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Long dsId,
            @RequestParam(required = false) String tableName,
            @RequestParam(required = false) String sqlKeyword,
            @RequestParam(required = false) Boolean isSlow,
            @RequestParam(required = false) Boolean isTimeout,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String timeFrom,
            @RequestParam(required = false) String timeTo,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {

        AuditQueryParam q = base(timeFrom, timeTo, page, size);
        q.setUserId(userId);
        q.setDsId(dsId);
        q.setTableName(trimToNull(tableName));
        q.setSqlKeyword(trimToNull(sqlKeyword));
        q.setIsSlow(isSlow);
        q.setIsTimeout(isTimeout);
        q.setSource(trimToNull(source));

        long total = queryLogMapper.countPage(q);
        if (total == 0) {
            return ApiResponse.ok(PageResult.empty(qPage(page), qSize(size)));
        }
        List<AuditQueryLog> rows = queryLogMapper.selectPage(q);
        Map<Long, String> tiers = tiersOf(rows.stream().map(AuditQueryLog::getDsId).toList());
        List<Map<String, Object>> records = new ArrayList<>(rows.size());
        for (AuditQueryLog r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("eventTime", fmt(r.getEventTime()));
            m.put("createdAt", fmt(r.getCreatedAt()));
            m.put("userId", r.getUserId());
            m.put("userName", r.getUserName());
            m.put("deptName", r.getDeptName());
            m.put("dsId", r.getDsId());
            m.put("dsName", r.getDsName());
            m.put("dsTier", tiers.get(r.getDsId()));
            m.put("dbType", r.getDbType());
            m.put("tableName", r.getTableName());
            m.put("sqlText", r.getSqlText());
            m.put("durationMs", r.getDurationMs());
            m.put("rowCount", r.getRowCount());
            m.put("scanRows", r.getScanRows());
            m.put("isSlow", Boolean.TRUE.equals(r.getIsSlow()));
            m.put("isTimeout", Boolean.TRUE.equals(r.getIsTimeout()));
            m.put("errorMsg", r.getErrorMsg());
            m.put("source", r.getSource());
            m.put("clientVersion", r.getClientVersion());
            m.put("ip", r.getIp());
            records.add(m);
        }
        return ApiResponse.ok(PageResult.of(records, total, qPage(page), qSize(size)));
    }

    /**
     * 变更日志检索（§2.2）—— 同时承担工单流转日志职责。
     *
     * <p>传 `bizNo=工单号` 即可看该工单的完整生命周期（本表 `category='TICKET'`）。
     */
    @GetMapping("/change-logs")
    @RequiresPerm(ClientPerms.AUDIT)
    public ApiResponse<PageResult<Map<String, Object>>> changeLogs(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Long dsId,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String bizType,
            @RequestParam(required = false) String bizNo,
            @RequestParam(required = false) String ticketBizType,
            @RequestParam(required = false) String operatorRole,
            @RequestParam(required = false) String timeFrom,
            @RequestParam(required = false) String timeTo,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {

        AuditQueryParam q = base(timeFrom, timeTo, page, size);
        q.setUserId(userId);
        q.setDsId(dsId);
        q.setCategory(trimToNull(category));
        q.setAction(trimToNull(action));
        q.setBizType(trimToNull(bizType));
        q.setBizNo(trimToNull(bizNo));
        q.setTicketBizType(trimToNull(ticketBizType));
        q.setOperatorRole(trimToNull(operatorRole));

        long total = changeLogMapper.countPage(q);
        if (total == 0) {
            return ApiResponse.ok(PageResult.empty(qPage(page), qSize(size)));
        }
        List<AuditChangeLog> rows = changeLogMapper.selectPage(q);
        Map<Long, String> tiers = tiersOf(rows.stream().map(AuditChangeLog::getDsId).toList());
        // 工单类日志附带语句明细：审计页要能直接看到「这次审批/执行的到底是哪几条 SQL」
        Map<Long, List<Map<String, Object>>> sqlsByTicket = ticketSqlsOf(rows);
        // OPS/CALIBER/CALC_PARAM 工单日志附带申请内容：运维报备的 opSql、口径/计算参数审核的 before/after 快照
        // —— 与 CHANGE 工单的 sqls 对应，审计页可不跳工单详情直接看内容
        Map<Long, TicketContent> contentsByTicket = ticketContentsOf(rows);
        List<Map<String, Object>> records = new ArrayList<>(rows.size());
        for (AuditChangeLog r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("eventTime", fmt(r.getEventTime()));
            m.put("createdAt", fmt(r.getCreatedAt()));
            m.put("category", r.getCategory() == null ? null : r.getCategory().name());
            m.put("action", r.getAction());
            m.put("bizType", r.getBizType() == null ? null : r.getBizType().name());
            m.put("bizId", r.getBizId());
            m.put("bizNo", r.getBizNo());
            m.put("ticketBizType", r.getTicketBizType() == null ? null : r.getTicketBizType().name());
            m.put("seqNo", r.getSeqNo());
            m.put("userId", r.getUserId());
            m.put("userName", r.getUserName());
            m.put("deptName", r.getDeptName());
            m.put("operatorRole", r.getOperatorRole() == null ? null : r.getOperatorRole().name());
            m.put("dsId", r.getDsId());
            m.put("dsName", r.getDsName());
            m.put("dsTier", tiers.get(r.getDsId()));
            m.put("fromValue", r.getFromValue());
            m.put("toValue", r.getToValue());
            m.put("detail", r.getDetail());
            m.put("extra", r.getExtra());
            // 仅工单类日志带 sqls（导出工单没有 ticket_sql 行，字段缺失即为「无语句」）
            // 注意：非工单类日志 bizId 为 null，必须先判空 —— Map.of() 的 containsKey(null) 会抛 NPE
            if (r.getBizId() != null && sqlsByTicket.containsKey(r.getBizId())) {
                m.put("sqls", sqlsByTicket.get(r.getBizId()));
            }
            // 工单业务类型：优先用日志快照（V20 起的行才有），历史行为 null 时回查工单兜底——
            // 否则口径/报备的老日志永远没有「查看」入口
            TicketContent content = r.getBizId() == null ? null : contentsByTicket.get(r.getBizId());
            if (r.getTicketBizType() == null && content != null && content.bizType() != null) {
                m.put("ticketBizType", content.bizType().name());
            }
            // OPS/CALIBER/CALC_PARAM 工单带 payload（ops_payload 解析后的 JSON 对象）：
            // OPS 含 opTitle/opDesc/opSql/opTime 等；CALIBER 含 op/before/after（指标前后快照）；
            // CALC_PARAM 含 op/before/target/deleteSnapshot（计算参数字段级前后快照，V22）。
            // 历史无 payload 或工单已删时字段缺失，前端显示「无内容」
            if (content != null && content.payload() != null) {
                m.put("payload", content.payload());
            }
            m.put("ip", r.getIp());
            m.put("clientVersion", r.getClientVersion());
            m.put("source", r.getSource() == null ? null : r.getSource().name());
            records.add(m);
        }
        return ApiResponse.ok(PageResult.of(records, total, qPage(page), qSize(size)));
    }

    /**
     * 批量取本页工单类日志对应的「工单业务类型 + 申请内容」。
     *
     * <p>CHANGE 工单的内容看 {@code sqls}（ticket_sql 逐条语句）；OPS / CALIBER / CALC_PARAM 工单没有
     * {@code ticket_sql} 行，内容都在 {@code ops_payload}：
     * <ul>
     *   <li>OPS（运维报备）：{@code opTitle / opDesc / opSql（操作 SQL）/ opTime / relatedTickets / ip}；</li>
     *   <li>CALIBER（口径审核）：{@code op（CREATE/UPDATE/DELETE）/ before / after（指标字段级前后快照）}；</li>
     *   <li>CALC_PARAM（计算参数审核，V22）：{@code op / before / target / deleteSnapshot（参数字段级前后快照）}。</li>
     * </ul>
     *
     * <p><b>为什么要回查工单</b>：{@code audit_change_log.ticket_biz_type} 是 V20 才加的列，
     * 历史行的该列为 NULL；只信快照的话，老的口径/报备日志就永远显示不出内容。
     * 这里对所有「TICKET + 有 bizId」的行都取一次工单（一页最多 20~30 条，一条 IN 查询），
     * 业务类型缺失时用 {@code ticket.biz_type} 兜底。
     */
    private Map<Long, TicketContent> ticketContentsOf(List<AuditChangeLog> rows) {
        Set<Long> ids = new LinkedHashSet<>();
        for (AuditChangeLog r : rows) {
            if (r.getCategory() == AuditCategory.TICKET && r.getBizId() != null) {
                ids.add(r.getBizId());
            }
        }
        if (ids.isEmpty()) {
            return new HashMap<>();
        }
        List<Ticket> tickets = ticketMapper.selectByIds(new ArrayList<>(ids));
        Map<Long, TicketContent> out = new HashMap<>();
        for (Ticket t : tickets) {
            Object payload = null;
            if (t.getBizType() == TicketBizType.OPS
                    || t.getBizType() == TicketBizType.CALIBER
                    || t.getBizType() == TicketBizType.CALC_PARAM) {
                payload = parseJsonOrNull(t.getOpsPayload());
            }
            out.put(t.getId(), new TicketContent(t.getBizType(), payload));
        }
        return out;
    }

    /** 工单内容载体：业务类型 + 申请内容（仅 OPS / CALIBER / CALC_PARAM 有 payload） */
    private record TicketContent(TicketBizType bizType, Object payload) {
    }

    /**
     * 批量取本页工单类日志对应的语句明细。
     *
     * <p>只有 {@code category=TICKET} 且带了 {@code bizId}（= {@code ticket.id}）的记录才需要；
     * 其它分类（授权 / 角色 / 数据源配置）没有语句，不查库。
     *
     * <p><b>注意</b>：{@code ticket_sql} 是可回写表（重试会重置执行结果），
     * 因此这里展示的是「该工单当前的语句快照」，用于回看变更内容与执行结果。
     */
    private Map<Long, List<Map<String, Object>>> ticketSqlsOf(List<AuditChangeLog> rows) {
        Set<Long> ids = new LinkedHashSet<>();
        for (AuditChangeLog r : rows) {
            if (r.getCategory() == AuditCategory.TICKET && r.getBizId() != null) {
                ids.add(r.getBizId());
            }
        }
        if (ids.isEmpty()) {
            // 必须是可变 HashMap：Map.of() 返回的不可变 Map 在 containsKey(null) 时会抛 NPE
            return new HashMap<>();
        }
        List<TicketSql> sqls = ticketSqlMapper.selectByTicketIds(new ArrayList<>(ids));
        Map<Long, List<Map<String, Object>>> out = new HashMap<>();
        for (TicketSql s : sqls) {
            List<Map<String, Object>> list = out.computeIfAbsent(s.getTicketId(), k -> new ArrayList<>());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seqNo", s.getSeqNo());
            m.put("sqlText", s.getSqlText());
            m.put("statementType", s.getStatementType() == null ? null : s.getStatementType().name());
            m.put("stmtClass", s.getStmtClass() == null ? null : s.getStmtClass().name());
            m.put("targetTable", s.getTargetTable());
            m.put("execStatus", s.getExecStatus() == null ? null : s.getExecStatus().name());
            m.put("affectedRows", s.getAffectedRows());
            m.put("errorCode", s.getErrorCode());
            m.put("errorMsg", s.getErrorMsg());
            m.put("durationMs", s.getDurationMs());
            list.add(m);
        }
        return out;
    }

    /**
     * 导出日志检索（§2.3）。
     *
     * <p>被拒绝的导出同样有记录（{@code isApproved=false} + {@code denyReason}），
     * 这是「导出管控」可追溯的关键。
     */
    @GetMapping("/export-logs")
    @RequiresPerm(ClientPerms.AUDIT)
    public ApiResponse<PageResult<Map<String, Object>>> exportLogs(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Long dsId,
            @RequestParam(required = false) String tableName,
            @RequestParam(required = false) Boolean isApproved,
            @RequestParam(required = false) String timeFrom,
            @RequestParam(required = false) String timeTo,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {

        AuditQueryParam q = base(timeFrom, timeTo, page, size);
        q.setUserId(userId);
        q.setDsId(dsId);
        q.setTableName(trimToNull(tableName));
        q.setIsApproved(isApproved);

        long total = exportLogMapper.countPage(q);
        if (total == 0) {
            return ApiResponse.ok(PageResult.empty(qPage(page), qSize(size)));
        }
        List<AuditExportLog> rows = exportLogMapper.selectPage(q);
        Map<Long, String> tiers = tiersOf(rows.stream().map(AuditExportLog::getDsId).toList());
        List<Map<String, Object>> records = new ArrayList<>(rows.size());
        for (AuditExportLog r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("eventTime", fmt(r.getEventTime()));
            m.put("createdAt", fmt(r.getCreatedAt()));
            m.put("userId", r.getUserId());
            m.put("userName", r.getUserName());
            m.put("deptName", r.getDeptName());
            m.put("dsId", r.getDsId());
            m.put("dsName", r.getDsName());
            m.put("dsTier", tiers.get(r.getDsId()));
            m.put("dbType", r.getDbType());
            m.put("tableName", r.getTableName());
            m.put("rowCount", r.getRowCount());
            m.put("columnsJson", r.getColumnsJson());
            m.put("fileSha256", r.getFileSha256());
            m.put("fileSize", r.getFileSize());
            m.put("exportChannel", r.getExportChannel());
            m.put("isApproved", Boolean.TRUE.equals(r.getIsApproved()));
            m.put("approveTicketNo", r.getApproveTicketNo());
            m.put("denyReason", r.getDenyReason());
            m.put("source", r.getSource() == null ? null : r.getSource().name());
            m.put("ip", r.getIp());
            m.put("clientVersion", r.getClientVersion());
            records.add(m);
        }
        return ApiResponse.ok(PageResult.of(records, total, qPage(page), qSize(size)));
    }

    // ------------------------------------------------------------------
    // §3 客户端导出事件上报
    // ------------------------------------------------------------------

    /**
     * 导出事件上报（§3）。
     *
     * <p>与 {@code POST /api/v1/exports} <b>是同一个接口</b>（契约原文如此），
     * 这里提供审计域下的等价入口，便于客户端按「审计上报」语义组织代码。
     * 全部校验逻辑复用 {@link QueryExportService#reportExport}，不另立真相。
     */
    @PostMapping("/exports")
    @RequiresPerm(ClientPerms.EXPORT)
    public ApiResponse<Void> reportExport(@Valid @RequestBody AuditExportLogReport req,
                                          HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        queryExportService.reportExport(me, req, ClientIp.of(request));
        return ApiResponse.ok();
    }

    // ------------------------------------------------------------------
    // §4 查询日志批量补报
    // ------------------------------------------------------------------

    /**
     * 批量补报（§4）。断网恢复后的唯一批量入口。
     *
     * <p>幂等键 {@code clientBatchId + userId}；批内任一条指向未授权数据源 → 整批拒收（40302）。
     */
    @PostMapping("/query-logs/batch")
    @RequiresPerm(ClientPerms.WB)
    public ApiResponse<BatchReportResult> batchReport(@Valid @RequestBody BatchQueryLogReport req,
                                                      HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(batchService.report(me, req, ClientIp.of(request)));
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private static AuditQueryParam base(String timeFrom, String timeTo, Integer page, Integer size) {
        AuditQueryParam q = new AuditQueryParam();
        int p = qPage(page);
        int s = qSize(size);
        q.setOffset((p - 1) * s);
        q.setSize(s);
        q.setFrom(parse(timeFrom, "timeFrom"));
        q.setTo(parse(timeTo, "timeTo"));
        return q;
    }

    private static LocalDateTime parse(String text, String field) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.trim(), INPUT);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    field + " 格式应为 yyyy-MM-dd HH:mm:ss，实际：" + text);
        }
    }

    private static int qPage(Integer page) {
        return page == null || page < 1 ? 1 : page;
    }

    private static int qSize(Integer size) {
        return size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
    }

    private static String fmt(LocalDateTime t) {
        return t == null ? null : t.format(TS);
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** JSON 文本 → 对象（历史数据可能是非 JSON 文本：原样返回，不丢信息） */
    private Object parseJsonOrNull(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Object>() {
            });
        } catch (Exception e) {
            return json;
        }
    }

    /**
     * 批量取数据源分级（dsId → L1/L2/L3），供审计列表展示。
     *
     * <p><b>语义说明</b>：审计三表只快照了 {@code ds_name}，没有 tier 快照，
     * 因此这里按 {@code ds_id} 实时关联 —— 展示的是<b>当前</b>分级。
     * 分级调整后历史记录会跟着变，这是刻意的取舍：审计页要回答「这条记录碰的是不是核心库」，
     * 用一个已经过期的旧分级反而更误导。库被删掉时返回 null（前端显示 —）。
     */
    private Map<Long, String> tiersOf(List<Long> dsIds) {
        // 必须是可变 Map：OPS 运维留痕的 ds_id 可以为 null，
        // Map.of() 返回的不可变 Map 在 get(null) 时会抛 NPE（整页 500）
        if (dsIds == null || dsIds.isEmpty()) {
            return new LinkedHashMap<>();
        }
        List<Long> distinct = dsIds.stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (distinct.isEmpty()) {
            return new LinkedHashMap<>();
        }
        List<DsDatasource> dss = dsMapper.selectByIds(distinct);
        if (dss == null || dss.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Map<Long, String> map = new LinkedHashMap<>();
        for (DsDatasource ds : dss) {
            map.put(ds.getId(), ds.getTier() == null ? null : ds.getTier().name());
        }
        return map;
    }
}
