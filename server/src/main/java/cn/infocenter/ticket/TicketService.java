package cn.infocenter.ticket;

import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.InfocenterProperties;
import cn.infocenter.gov.GovMetricService;
import cn.infocenter.domain.entity.*;
import cn.infocenter.domain.enums.*;
import cn.infocenter.mapper.*;
import cn.infocenter.security.LoginUser;
import cn.infocenter.ticket.TicketExecutor.ExecOutcome;
import cn.infocenter.ticket.TicketExecutor.StmtResult;
import cn.infocenter.ticket.assess.DangerRules;
import cn.infocenter.ticket.assess.SecLevelRule;
import cn.infocenter.ticket.assess.SqlAssessor;
import cn.infocenter.ticket.assess.SqlParseItem;
import cn.infocenter.ticket.dto.TicketDtos.*;
import cn.infocenter.ticket.dto.TicketRequests;
import cn.infocenter.ticket.dto.TicketRequests.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 工单域业务服务 —— 「判定 → 提审 → 审批 → 执行 → 放行」全链路。
 *
 * <p><b>六条不可让步的语义</b>（对应契约 §1 红线段）：
 * <ol>
 *   <li><b>服务端重做解析</b>：入参不含等级结论，全部由 {@link SqlAssessor} 独立计算；</li>
 *   <li><b>判定快照</b>：提交时把等级 / 审批人数 / Owner 要求 / 危险明细写入 {@code ticket}，之后不再重算；</li>
 *   <li><b>会签硬约束</b>：放行条件恒为 {@code approvedCount == approverCount}，任一驳回即终态；</li>
 *   <li><b>审批 ≠ 执行</b>：全部通过只到 {@code APPROVED}，提交人点执行才落库；</li>
 *   <li><b>自审禁止</b>：勾选人含提交人本人一律 {@code 42202}，不做静默剔除；</li>
 *   <li><b>免审批仍建单</b>：{@code minApprovers=0} 时直接 {@code APPROVED}，工单与审计照写。</li>
 * </ol>
 */
@Service
public class TicketService {

    private static final Logger log = LoggerFactory.getLogger(TicketService.class);

    private static final DateTimeFormatter TICKET_NO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 同一用户对同一数据源提交相同 SQL 的冷却时间（契约 §3：42901） */
    private static final long RESUBMIT_COOLDOWN_MS = 30_000L;

    private final TicketMapper ticketMapper;
    private final TicketSqlMapper ticketSqlMapper;
    private final TicketApproverMapper approverMapper;
    private final DsDatasourceMapper dsMapper;
    private final DsAuditorMapper dsAuditorMapper;
    private final SysUserMapper sysUserMapper;
    private final SysUserDsGrantMapper grantMapper;
    private final PolicyApprovalMatrixMapper matrixMapper;
    private final AuditChangeLogMapper changeLogMapper;
    private final AuditService auditService;
    private final TicketExecutor executor;
    private final ObjectMapper objectMapper;
    private final InfocenterProperties infocenterProps;
    private final SecLevelRule secLevelRule;
    private final cn.infocenter.mapper.TicketImportFileMapper importFileMapper;
    private final cn.infocenter.excelimport.ExcelImportService excelImportService;
    private final cn.infocenter.excelimport.ExcelImportProperties excelImportProps;

    /** 重复提交冷却：userId|dsId|hash → 上次提交时间戳 */
    private final Map<String, Long> lastSubmitAt = new java.util.concurrent.ConcurrentHashMap<>();

    public TicketService(TicketMapper ticketMapper,
                         TicketSqlMapper ticketSqlMapper,
                         TicketApproverMapper approverMapper,
                         DsDatasourceMapper dsMapper,
                         DsAuditorMapper dsAuditorMapper,
                         SysUserMapper sysUserMapper,
                         SysUserDsGrantMapper grantMapper,
                         PolicyApprovalMatrixMapper matrixMapper,
                         AuditChangeLogMapper changeLogMapper,
                         AuditService auditService,
                         TicketExecutor executor,
                         ObjectMapper objectMapper,
                         InfocenterProperties infocenterProps,
                         SecLevelRule secLevelRule,
                         OpsAuditService opsAuditService,
                         @org.springframework.context.annotation.Lazy GovMetricService govMetricService,
                         @org.springframework.context.annotation.Lazy cn.infocenter.gov.GovCalcParamService govCalcParamService,
                         @org.springframework.context.annotation.Lazy cn.infocenter.metric.MetricRegistryService metricRegistryService,
                         cn.infocenter.mapper.TicketImportFileMapper importFileMapper,
                         cn.infocenter.excelimport.ExcelImportService excelImportService,
                         cn.infocenter.excelimport.ExcelImportProperties excelImportProps,
                         @org.springframework.context.annotation.Lazy cn.infocenter.excelimport.ExcelImportExecutor excelImportExecutor) {
        this.ticketMapper = ticketMapper;
        this.ticketSqlMapper = ticketSqlMapper;
        this.approverMapper = approverMapper;
        this.dsMapper = dsMapper;
        this.dsAuditorMapper = dsAuditorMapper;
        this.sysUserMapper = sysUserMapper;
        this.grantMapper = grantMapper;
        this.matrixMapper = matrixMapper;
        this.changeLogMapper = changeLogMapper;
        this.auditService = auditService;
        this.executor = executor;
        this.objectMapper = objectMapper;
        this.infocenterProps = infocenterProps;
        this.secLevelRule = secLevelRule;
        this.opsAuditService = opsAuditService;
        this.govMetricService = govMetricService;
        this.govCalcParamService = govCalcParamService;
        this.metricRegistryService = metricRegistryService;
        this.importFileMapper = importFileMapper;
        this.excelImportService = excelImportService;
        this.excelImportProps = excelImportProps;
        this.excelImportExecutor = excelImportExecutor;
    }

    /** 运维操作报备（V14）：审核人候选查询 + 审批通过物化钩子（单向依赖，无环） */
    private final OpsAuditService opsAuditService;

    /** 口径审核（V16）：审批通过自动落库钩子。@Lazy 断环——GovMetricService 依赖本类 toView */
    private final GovMetricService govMetricService;

    /** 计算参数审核（V22）：审批通过自动落库钩子。@Lazy 断环——GovCalcParamService 依赖本类 toView */
    private final cn.infocenter.gov.GovCalcParamService govCalcParamService;

    /** 指标台账审核（V25）：审批通过自动发布/回拨指针钩子。@Lazy 断环——MetricRegistryService 依赖本类 toViewPublic */
    private final cn.infocenter.metric.MetricRegistryService metricRegistryService;

    /** Excel 导入异步执行器（V24）。@Lazy 断环——执行器依赖本类 toViewPublic，本类 execute 又要分流给它 */
    private final cn.infocenter.excelimport.ExcelImportExecutor excelImportExecutor;

    // ==================================================================
    // §2 判定预检（不落库）
    // ==================================================================

    /**
     * 判定预检：纯计算，不写任何表。
     *
     * <p>失败语义：无 {@code can_submit} → 40302；R7（存储过程 / 动态 SQL）→ 42203；
     * 语句数超限 → 42201。
     */
    public Assessment assess(LoginUser user, Long dsId, String sql, boolean multiStatement, String delimiter) {
        DsDatasource ds = requireEnabledDs(dsId);
        requireSubmitGrant(user.userId(), dsId, null);
        return doAssess(user, ds, sql, multiStatement, delimiter).assessment();
    }

    /**
     * 判定结果载体：对外视图 + 解析产物。
     *
     * <p>特意做成返回值而不是实例字段 —— Service 是单例，多请求并发时字段会互相覆盖，
     * 导致 A 工单落库用到 B 工单的模板哈希（放行名单会串号）。
     */
    private record AssessResult(Assessment assessment, List<SqlParseItem> items) {
    }

    /** 判定内核调用点（assess / submit 共用，保证两次结论一致） */
    private AssessResult doAssess(LoginUser user, DsDatasource ds, String sql,
                                  boolean multiStatement, String delimiter) {
        if (sql == null || sql.isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "SQL 不能为空");
        }
        // 多语句分隔符校验（单语句模式忽略 delimiter，恒 null）
        String delim;
        try {
            delim = TicketRequests.normalizeDelimiter(multiStatement, delimiter);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.INVALID_PARAM, e.getMessage());
        }
        // D14 放行名单 = 平台级总开关 && 库级开关。总开关默认关闭（所有变更语句一律审批），
        // 关闭时连查库动作都不发生，历史放行资格即刻失效。
        boolean whitelistEnabled = infocenterProps.isTicketStmtWhitelistEnabled()
                && Boolean.TRUE.equals(ds.getIsStmtWhitelistEnabled());

        // 放行名单判定器：仅当总开关与库级开关都开启时才真正查库
        SqlAssessor.WhitelistMatcher matcher = whitelistEnabled
                ? (targetTable, hash) -> {
                    if (targetTable == null || hash == null) {
                        return false;
                    }
                    TicketSql hit = ticketSqlMapper.selectWhitelistHit(user.userId(), ds.getId(), targetTable, hash);
                    return hit != null;
                }
                : null;

        List<SqlParseItem> items = SqlAssessor.parse(sql, matcher, whitelistEnabled, multiStatement, delim);
        if (items.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "SQL 不能为空");
        }
        if (items.size() > DangerRules.STMT_COUNT_LIMIT) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "单工单语句数不能超过 " + DangerRules.STMT_COUNT_LIMIT + " 条，当前 " + items.size() + " 条");
        }

        // R7 BLOCK：提示改写，不进工单
        for (SqlParseItem it : items) {
            if (it.dangerRuleCodes.contains("R7")) {
                throw new BizException(ErrorCode.HIGH_RISK_BLOCKED,
                        "第 " + it.seqNo + " 条为存储过程或动态 SQL，平台不允许这类语句进工单，请改写为可直接执行的 DML/DDL");
            }
        }

        // 整单等级取最严
        StmtClass whole = StmtClass.READ_ONLY;
        for (SqlParseItem it : items) {
            if (rank(it.stmtClass) > rank(whole)) {
                whole = it.stmtClass;
            }
        }

        // 写语句的表级授权闸门（具体表行优先于 * 行）+ 敏感表匹配
        int writeCount = 0;
        boolean allWhitelistHit = true;
        Set<String> ruleCodes = new LinkedHashSet<>();
        boolean fullTable = false;
        // 敏感表：逐条写语句匹配表级分级（表级为主，无记录按库）
        SecurityLevel wholeSecLevel = null;
        for (SqlParseItem it : items) {
            ruleCodes.addAll(it.dangerRuleCodes);
            if (it.statementType == StatementType.SELECT) {
                continue;
            }
            writeCount++;
            requireSubmitGrant(user.userId(), ds.getId(), it.targetTable);
            if (!it.whitelistHit) {
                allWhitelistHit = false;
            }
            if ((it.statementType == StatementType.UPDATE || it.statementType == StatementType.DELETE)
                    && (!it.hasWhere || it.isTautology)) {
                fullTable = true;
            }
            // 敏感表匹配：命中即记录等级（整单取最严），判定依据进 judgeDetail
            SecTableLevel secRow = secLevelRule.find(ds.getId(), ds.getDbName(), it.targetTable);
            if (secRow != null && secRow.getSecurityLevel() != null) {
                it.judgeDetail.put("securityLevel", secRow.getSecurityLevel().name());
                it.judgeDetail.put("secCrossCenter", !SecLevelRule.isInternalUser(secRow, user.centerName()));
                if (wholeSecLevel == null || secRow.getSecurityLevel().rank() > wholeSecLevel.rank()) {
                    wholeSecLevel = secRow.getSecurityLevel();
                }
            }
        }

        // 查矩阵（tier × stmtClass）；查不到 fail-safe 按高危兜底
        int minApprovers;
        boolean requireOwner;
        PolicyApprovalMatrix row = matrixMapper.selectByTierAndClass(ds.getTier(), whole);
        if (row == null) {
            log.warn("审批矩阵缺失：tier={} stmtClass={}，按高危兜底", ds.getTier(), whole);
            minApprovers = Math.max(2, whole == StmtClass.HIGH_RISK ? 2 : 1);
            requireOwner = ds.getTier() == DsTier.L3;
            ruleCodes.add("MATRIX_FALLBACK");
        } else {
            minApprovers = row.getMinApprovers() == null ? 1 : row.getMinApprovers();
            requireOwner = Boolean.TRUE.equals(row.getRequireOwner());
        }

        // 敏感表就高提升（表级为主：有记录以表级为准，只升不降）。
        // 逐条命中行取最严提升档：任一语句是 L4 → 整单 ≥2 人 + Owner；
        // L3 → ≥1 人。跨中心成员命中 L2 也提到 L3 档（工单必经）。
        if (wholeSecLevel != null) {
            int secMinApprovers = 0;
            boolean secRequireOwner = false;
            for (SqlParseItem it : items) {
                if (it.statementType == StatementType.SELECT
                        || !it.judgeDetail.containsKey("securityLevel")) {
                    continue;
                }
                SecTableLevel secRow = secLevelRule.find(ds.getId(), ds.getDbName(), it.targetTable);
                boolean internal = SecLevelRule.isInternalUser(secRow, user.centerName());
                SecLevelRule.Upgrade one = SecLevelRule.judgeChangeUpgrade(secRow, internal);
                if (one != null) {
                    secMinApprovers = Math.max(secMinApprovers, one.minApprovers());
                    secRequireOwner = secRequireOwner || one.requireOwner();
                }
            }
            if (secMinApprovers > 0) {
                minApprovers = Math.max(minApprovers, secMinApprovers);
                requireOwner = requireOwner || secRequireOwner;
                ruleCodes.add("SEC_LEVEL_RISK");
            }
        }

        // 放行命中 ⇒ 免审（whitelistEnabled=false 时 matcher 为 null，item.whitelistHit 恒 false，此分支不触发）
        boolean whitelistHit = writeCount > 0 && allWhitelistHit && whitelistEnabled;
        if (whitelistHit) {
            minApprovers = 0;
            requireOwner = false;
        }

        List<StmtAssessItem> stmtViews = new ArrayList<>();
        for (SqlParseItem it : items) {
            boolean whereNotApplicable = Boolean.TRUE.equals(it.judgeDetail.get("whereNotApplicable"));
            Object secLevel = it.judgeDetail.get("securityLevel");
            stmtViews.add(new StmtAssessItem(
                    it.seqNo, it.sqlText,
                    it.statementType.name(), it.stmtClass.name(),
                    it.targetTable, it.readTables,
                    it.hasWhere, it.isTautology, whereNotApplicable,
                    secLevel == null ? null : String.valueOf(secLevel), null,
                    List.copyOf(it.dangerRuleCodes), it.whitelistHit, it.judgeDetail));
        }
        Assessment assessment = new Assessment(stmtViews, items.size(), whole.name(), minApprovers, requireOwner,
                null, null, fullTable, List.copyOf(ruleCodes), whitelistHit, writeCount, wholeSecLevel == null ? null : wholeSecLevel.name());
        return new AssessResult(assessment, items);
    }

    /**
     * 导出工单的敏感表匹配（表名归一化：去 schema 前缀 + 转小写）。
     *
     * <p>导出工单没有 SQL 解析产物，表名来自客户端请求，可能带 {@code dbo.} 前缀或大小写混杂，
     * 直接拿去和清单里的「小写纯表名」比对会漏命中。
     *
     * @return 命中的分级行；未配置 / 表名为空返回 {@code null}
     */
    private SecTableLevel secRowForExport(DsDatasource ds, String rawTable) {
        if (ds == null || rawTable == null || rawTable.isBlank()) {
            return null;
        }
        String t = rawTable.trim();
        int dot = t.lastIndexOf('.');
        if (dot >= 0) {
            t = t.substring(dot + 1);
        }
        t = t.trim().toLowerCase();
        if (t.isEmpty() || "unknown".equals(t)) {
            return null;
        }
        return secLevelRule.find(ds.getId(), ds.getDbName(), t);
    }

    private int rank(StmtClass c) {
        return switch (c) {
            case READ_ONLY -> 0;
            case NORMAL -> 1;
            case HIGH_RISK -> 2;
        };
    }

    // ==================================================================
    // §3.1 提单前候选审核人
    // ==================================================================

    /**
     * 候选审核人池（{@code ds_auditor} 活跃行，排除当前登录人）。
     *
     * <p>池子人数不足 {@code minApprovers} 时<b>正常返回</b>，由前端提示「审核人不足」——
     * 不做静默降级，也不替用户自动补人。
     */
    public AuditorPool auditors(LoginUser user, Long dsId) {
        DsDatasource ds = requireEnabledDs(dsId);
        requireSubmitGrant(user.userId(), dsId, null);

        List<DsAuditor> active = dsAuditorMapper.selectActiveByDsId(dsId);
        List<Long> userIds = new ArrayList<>();
        for (DsAuditor a : active) {
            if (a.getUserId() != null && !a.getUserId().equals(user.userId())) {
                userIds.add(a.getUserId());
            }
        }
        Map<Long, SysUser> userMap = loadUsers(userIds);
        List<AuditorOption> options = new ArrayList<>();
        for (DsAuditor a : active) {
            if (a.getUserId() == null || a.getUserId().equals(user.userId())) {
                continue;
            }
            SysUser u = userMap.get(a.getUserId());
            options.add(new AuditorOption(a.getUserId(),
                    u == null ? null : u.getName(),
                    u == null ? null : u.getDeptName(),
                    a.getAuditorKind() == null ? AuditorKind.AUDITOR.name() : a.getAuditorKind().name()));
        }

        PolicyApprovalMatrix row = matrixMapper.selectByTierAndClass(ds.getTier(), StmtClass.NORMAL);
        int minApprovers = row == null ? 1 : (row.getMinApprovers() == null ? 1 : row.getMinApprovers());
        boolean requireOwner = row != null && Boolean.TRUE.equals(row.getRequireOwner());
        // 与 doAssess 同口径：平台总开关关闭时，库级开关形同虚设（前端提示「全部语句需审批」）
        boolean whitelistEnabled = infocenterProps.isTicketStmtWhitelistEnabled()
                && Boolean.TRUE.equals(ds.getIsStmtWhitelistEnabled());
        return new AuditorPool(minApprovers, requireOwner, whitelistEnabled, options);
    }

    // ==================================================================
    // §3 提交工单
    // ==================================================================

    /**
     * 审批人校验（变更工单与导出工单共用）。
     *
     * <p>四条规则缺一不可，且全部<b>服务端</b>执行 —— 客户端禁用按钮只是体验层：
     * <ol>
     *   <li><b>自审禁止</b>：勾选人不得含提交人本人（不做静默剔除，直接 42202）；</li>
     *   <li><b>候选池约束</b>：只能勾 {@code ds_auditor} 活跃行里的人；</li>
     *   <li><b>人数下限</b>：勾选数 ≥ 矩阵算出的 {@code minApprovers}；</li>
     *   <li><b>Owner 强制</b>：{@code requireOwner=1} 时至少含 1 名 {@code OWNER}。</li>
     * </ol>
     *
     * @return 勾选人 → 审核角色 的映射（写入 {@code ticket_approver.auditor_kind} 快照用）
     */
    private Map<Long, AuditorKind> validateApprovers(LoginUser user, Long dsId, List<Long> picked,
                                                    int minApprovers, boolean requireOwner) {
        Map<Long, AuditorKind> kindOf = new HashMap<>();
        if (minApprovers <= 0) {
            // 免审批：不写审批人行，勾选内容直接忽略
            return kindOf;
        }
        if (picked.contains(user.userId())) {
            throw new BizException(ErrorCode.RULE_VIOLATION, "不能把自己选为审核人（自审禁止）");
        }
        List<DsAuditor> active = dsAuditorMapper.selectActiveByDsId(dsId);
        Set<Long> inPool = new HashSet<>();
        for (DsAuditor da : active) {
            if (da.getUserId() != null && Boolean.TRUE.equals(da.getIsActive())) {
                inPool.add(da.getUserId());
                kindOf.put(da.getUserId(),
                        da.getAuditorKind() == null ? AuditorKind.AUDITOR : da.getAuditorKind());
            }
        }
        for (Long uid : picked) {
            if (!inPool.contains(uid)) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "用户 " + uid + " 不在该数据源的审核人候选池中，请联系管理员");
            }
        }
        if (picked.size() < minApprovers) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "该工单需要至少 " + minApprovers + " 名审核人，当前勾选 " + picked.size() + " 人");
        }
        if (requireOwner && picked.stream().noneMatch(uid -> kindOf.get(uid) == AuditorKind.OWNER)) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "该工单必须包含 1 名数据 Owner 审核，当前勾选的人里没有 Owner");
        }
        return kindOf;
    }

    /**
     * 提交工单：服务端完整重跑判定链路，不信任客户端预检结果。
     *
     * <p>动作顺序严格对齐契约 §3「服务端动作顺序」1~7。
     */
    @Transactional
    public TicketView submit(LoginUser user, SubmitRequest req, String ip, String clientVersion) {
        DsDatasource ds = requireEnabledDs(req.dsId());
        requireSubmitGrant(user.userId(), req.dsId(), null);

        //  ② 判定链路
        AssessResult ar = doAssess(user, ds, req.sql(), req.multi(), req.delimiter());
        Assessment a = ar.assessment();
        if (a.writeCount() == 0) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "工单内至少需要 1 条变更语句；纯查询请直接在 SQL 工作台执行");
        }

        /*
         * 30 秒内重复提交同一 SQL → 42901。
         *
         * <p><b>只在真正落库后才记窗口</b>（见方法末尾）：早先写成"进到这里就记"，
         * 导致用户因「审核人未选够」被 42202 拒后再补选重提，会撞上自己刚才那次
         * 失败尝试留下的 30 秒窗口 —— 明明一张单都没建成。
         * 防重是防重复落库，不是防用户改正错误。（resubmit 已同口径修正）
         */
        String ckey = user.userId() + "|" + req.dsId() + "|"
                + (a.stmts().isEmpty() ? "" : String.valueOf(a.stmts().get(0).sqlText().hashCode()));
        long now = System.currentTimeMillis();
        Long last = lastSubmitAt.get(ckey);
        if (last != null && now - last < RESUBMIT_COOLDOWN_MS) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS,
                    "30 秒内不能重复提交相同 SQL，请稍后再试");
        }

        // ③ 审批人数校验（免审批时跳过）
        List<Long> picked = req.auditorUserIds() == null ? List.of() : req.auditorUserIds();
        Map<Long, AuditorKind> kindOf = validateApprovers(
                user, req.dsId(), picked, a.minApprovers(), a.requireOwner());

        boolean autoApprove = a.minApprovers() == 0;

        // ④ 写 ticket（判定快照）
        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.CHANGE)
                .dsId(ds.getId())
                .dsNameSnapshot(ds.getDsName())
                .dbTypeSnapshot(ds.getDbType())
                .title(req.title().trim())
                .reason(req.reason().trim())
                .status(TicketStatus.DRAFT)
                .stmtClass(StmtClass.valueOf(a.stmtClass()))
                .minApprovers(a.minApprovers())
                .requireOwner(a.requireOwner())
                .estAffectedRows(a.estAffectedRows())
                .estScanRows(a.estScanRows())
                .isFullTable(a.isFullTable())
                .dangerSnapshot(toJson(snapshotOf(a)))
                .approverCount(autoApprove ? 0 : picked.size())
                .approvedCount(0)
                .rejectedCount(0)
                .expectExecAt(parseDateTime(req.expectExecAt()))
                .createdBy(user.userId())
                .build();
        ticketMapper.insert(t);

        // ④ 写 ticket_sql（逐条快照 + 放行模板）
        writeSqlRows(t, a, ar.items());

        // ⑤ 写 ticket_approver（免审批不写审批人行）
        if (!autoApprove) {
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
                        .auditorKind(kindOf.getOrDefault(uid, AuditorKind.AUDITOR))
                        .seqNo(seq)
                        .status(ApproverStatus.PENDING)
                        .build());
            }
        }

        // ⑥ 状态流转：免审批直接 APPROVED（工单照建、审计照写）
        if (autoApprove) {
            ticketMapper.markApprovedFromDraft(t.getId());
        } else {
            ticketMapper.markSubmitted(t.getId());
        }

        // 全部校验通过、工单已落库：此时才记防重窗口（见上方 ckey 注释）
        lastSubmitAt.put(ckey, now);

        // ⑦ 审计
        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.SUBMIT,
                TicketStatus.DRAFT, fresh.getStatus(),
                user.userId(), user.name(), user.deptName(),
                operatorRoleOf(user),
                autoApprove
                        ? "免审批提交（" + (a.whitelistHit() ? "命中语句放行名单）" : "审批人数为 0）")
                        : "提交审核，勾选 " + picked.size() + " 名审核人");
        return toView(fresh);
    }

    /**
     * 提交导出审批工单（{@code bizType=EXPORT}，S4 §3.3）。
     *
     * <p><b>与变更工单的区别只有三处</b>：
     * <ol>
     *   <li>没有 SQL —— 不写 {@code ticket_sql}、不做判定内核、{@code stmtClass} 固定 {@code READ_ONLY}；</li>
     *   <li>{@code export_payload} 记「导什么」（表 / 行数 / 列 / 过滤条件）；</li>
     *   <li>执行由客户端完成（导出文件），服务端只负责审批 + 事后留痕。</li>
     * </ol>
     * <b>审批链路完全复用</b>：同一个 {@code ticket_approver} 表、同一套会签规则、同一个审计类别。
     *
     * <p><b>审批人数口径</b>：用 {@code tier × NORMAL} 矩阵行 —— 导出对目标库零写入，
     * 风险来自「数据外流」而非「改坏数据」，因此等级按普通处理；L3 仍会因
     * {@code requireOwner=1} 强制 Owner 参与，这是导出场景最需要的把关人。
     */
    @Transactional
    public TicketView submitExport(LoginUser user, Long dsId, String tableName, int rowCount,
                                   List<String> columns, String filter, String reason,
                                   List<Long> auditorUserIds, String ip, String clientVersion) {
        DsDatasource ds = requireEnabledDs(dsId);
        // 导出前置：必须能查这张表（不能查凭什么导）
        requireSubmitGrant(user.userId(), dsId, null);
        requireQueryGrantOrThrow(user.userId(), dsId, tableName);

        PolicyApprovalMatrix row = matrixMapper.selectByTierAndClass(ds.getTier(), StmtClass.NORMAL);
        int minApprovers = row == null ? 1 : (row.getMinApprovers() == null ? 1 : row.getMinApprovers());
        boolean requireOwner = row != null && Boolean.TRUE.equals(row.getRequireOwner());

        /*
         * 敏感表就高提升（V12）：导出同样按表级就严。
         *
         * <p>导出工单没有 SQL，走不到 doAssess 的逐条提升；若不复用同一套口径，
         * 「变更 L4 要 2 人 + Owner、导出 L4 却只要 1 人」就成了绕过口子 ——
         * 而导出恰恰是数据外流风险最高的动作。
         *
         * <p>复用 {@link SecLevelRule#judgeChangeUpgrade}：它只按等级给「≥1 人」或
         * 「≥2 人 + Owner」，与语句类型无关，导出场景语义一致。
         */
        SecTableLevel exportSecRow = secRowForExport(ds, tableName);
        if (exportSecRow != null) {
            boolean internal = SecLevelRule.isInternalUser(exportSecRow, user.centerName());
            SecLevelRule.Upgrade up = SecLevelRule.judgeChangeUpgrade(exportSecRow, internal);
            if (up != null) {
                minApprovers = Math.max(minApprovers, up.minApprovers());
                requireOwner = requireOwner || up.requireOwner();
            }
        }

        List<Long> picked = auditorUserIds == null ? List.of() : auditorUserIds;
        Map<Long, AuditorKind> kindOf = validateApprovers(user, dsId, picked, minApprovers, requireOwner);
        boolean autoApprove = minApprovers == 0;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tableName", tableName);
        payload.put("rowCount", rowCount);
        payload.put("columns", columns == null ? List.of() : columns);
        payload.put("filter", filter);

        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.EXPORT)
                .dsId(ds.getId())
                .dsNameSnapshot(ds.getDsName())
                .dbTypeSnapshot(ds.getDbType())
                .title("导出申请：" + ds.getDsName() + "." + tableName + "（" + rowCount + " 行）")
                .reason(reason.trim())
                .status(TicketStatus.DRAFT)
                // 导出无 SQL 判定：等级固定只读，审批人数来自矩阵而非语句分析
                .stmtClass(StmtClass.READ_ONLY)
                .minApprovers(minApprovers)
                .requireOwner(requireOwner)
                .estAffectedRows(null)
                .estScanRows((long) rowCount)
                .isFullTable(false)
                .dangerSnapshot(toJson(Map.of(
                        "bizType", "EXPORT",
                        "rowCount", rowCount,
                        "columns", columns == null ? List.of() : columns,
                        "minApprovers", minApprovers,
                        "requireOwner", requireOwner)))
                .exportPayload(toJson(payload))
                .approverCount(autoApprove ? 0 : picked.size())
                .approvedCount(0)
                .rejectedCount(0)
                .createdBy(user.userId())
                .build();
        ticketMapper.insert(t);

        if (!autoApprove) {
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
                        .auditorKind(kindOf.getOrDefault(uid, AuditorKind.AUDITOR))
                        .seqNo(seq)
                        .status(ApproverStatus.PENDING)
                        .build());
            }
        }

        if (autoApprove) {
            ticketMapper.markApprovedFromDraft(t.getId());
        } else {
            ticketMapper.markSubmitted(t.getId());
        }

        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.SUBMIT,
                TicketStatus.DRAFT, fresh.getStatus(),
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                autoApprove
                        ? "导出申请免审批（" + tableName + " " + rowCount + " 行）"
                        : "导出申请提交审核，勾选 " + picked.size() + " 名审核人（" + tableName + " " + rowCount + " 行）");
        return toView(fresh);
    }

    // ==================================================================
    // §3.4 Excel 导入提单（V24，biz_type='IMPORT'）
    // ==================================================================

    /**
     * Excel 导入建表提单：重读临时文件重做类型推断（红线「服务端重做解析」，
     * 不信任解析预览接口的结论）→ 表冲突再查一次 → 矩阵 tier × NORMAL → 会签审批。
     *
     * <p>与 {@link #submitExport} 的差异：
     * <ul>
     *   <li>{@code stmtClass} 固定 {@code NORMAL}（建表 + 插自有数据 = 普通 DDL+DML），</li>
     *   <li>{@code ticket_sql} 写 1 行 CREATE TABLE 全文 —— 审批人能看到完整 DDL；</li>
     *   <li>执行由系统异步完成（{@code ExcelImportExecutor}），进度可轮询。</li>
     * </ul>
     * <b>审批规则跟随目标库</b>：矩阵按 {@code ds.tier × NORMAL} 查，授权闸门用该库 {@code can_submit}；
     * 新表无敏感分级记录，不触发就高提升。
     */
    @Transactional
    public TicketView submitImport(LoginUser user, cn.infocenter.excelimport.dto.ExcelImportDtos.SubmitImportRequest req,
                                   String ip, String clientVersion) {
        DsDatasource ds = requireEnabledDs(req.dsId());
        requireSubmitGrant(user.userId(), req.dsId(), null);

        // ① importId 校验：存在、未被绑定（一文件一单）、未过期
        TicketImportFile file = importFileMapper.selectByImportId(req.importId());
        if (file == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "导入文件不存在或已过期，请重新上传");
        }
        if (!user.userId().equals(file.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只能使用本人上传的导入文件提单");
        }
        if (file.getTicketId() != null) {
            throw new BizException(ErrorCode.RULE_VIOLATION, "该导入文件已绑定其他工单，请重新上传");
        }
        java.nio.file.Path xlsx = excelImportService.fileOf(file.getImportId());
        if (!java.nio.file.Files.exists(xlsx)) {
            throw new BizException(ErrorCode.RULE_VIOLATION, "导入文件已过期清理，请重新上传");
        }

        // ② 服务端重做解析（红线：不信任解析预览接口的结论）
        cn.infocenter.excelimport.ExcelImportService.SheetParse sp =
                excelImportService.reparse(xlsx, file.getSheetName());

        // ③ 目标表名（请求指定优先，缺省由文件名派生）+ 冲突检查（默认拒绝）
        String rawName = req.tableName() == null || req.tableName().isBlank()
                ? file.getFileName() : req.tableName();
        String sanitized = cn.infocenter.excelimport.IdentifierSanitizer.sanitizeTableName(rawName);
        if (excelImportService.tableExists(ds, sanitized)) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "目标表 " + sanitized + " 已存在，请更换表名（预览接口返回的建议名可用）");
        }

        // ④ 审批人数：查矩阵 tier × NORMAL（审批规则跟随目标库；新表无敏感分级，不触发就高提升）
        PolicyApprovalMatrix row = matrixMapper.selectByTierAndClass(ds.getTier(), StmtClass.NORMAL);
        int minApprovers;
        boolean requireOwner;
        if (row == null) {
            log.warn("审批矩阵缺失：tier={} stmtClass=NORMAL，按兜底口径", ds.getTier());
            minApprovers = 2;
            requireOwner = ds.getTier() == DsTier.L3;
        } else {
            minApprovers = row.getMinApprovers() == null ? 1 : row.getMinApprovers();
            requireOwner = Boolean.TRUE.equals(row.getRequireOwner());
        }

        List<Long> picked = req.auditorUserIds() == null ? List.of() : req.auditorUserIds();
        Map<Long, AuditorKind> kindOf = validateApprovers(user, req.dsId(), picked, minApprovers, requireOwner);
        boolean autoApprove = minApprovers == 0;

        // ⑤ 生成 DDL + payload（审批人在 ticket_sql 里能看到完整 CREATE TABLE）
        String ddl = cn.infocenter.excelimport.DdlBuilder.buildCreateTable(
                ds.getDbType(), ds.getSchemaName(), sanitized, sp.cols(), file.getFileName());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("importId", file.getImportId());
        payload.put("fileName", file.getFileName());
        payload.put("fileSize", file.getFileSize());
        payload.put("sheetName", sp.selectedSheet());
        payload.put("sheetNo", sp.sheetNo());
        payload.put("targetTable", sanitized);
        payload.put("schema", ds.getDbType() == DbType.SQLSERVER
                ? (ds.getSchemaName() == null || ds.getSchemaName().isBlank() ? "dbo" : ds.getSchemaName())
                : null);
        payload.put("dbType", ds.getDbType().name());
        payload.put("columns", sp.payloadColumns());
        payload.put("totalRows", sp.totalRows());
        payload.put("batchSize", excelImportProps.getBatchSize());

        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.IMPORT)
                .dsId(ds.getId())
                .dsNameSnapshot(ds.getDsName())
                .dbTypeSnapshot(ds.getDbType())
                .title(req.title().trim())
                .reason(req.reason().trim())
                .status(TicketStatus.DRAFT)
                // 导入内容结构化（非任意 SQL）：等级 NORMAL，审批人数来自矩阵 tier × NORMAL
                .stmtClass(StmtClass.NORMAL)
                .minApprovers(minApprovers)
                .requireOwner(requireOwner)
                .estAffectedRows(null)
                .estScanRows(sp.totalRows())
                .isFullTable(false)
                .dangerSnapshot(toJson(Map.of(
                        "bizType", "IMPORT",
                        "fileName", file.getFileName(),
                        "sheetName", String.valueOf(payload.get("sheetName")),
                        "totalRows", sp.totalRows(),
                        "targetTable", sanitized,
                        "minApprovers", minApprovers,
                        "requireOwner", requireOwner)))
                .importPayload(toJson(payload))
                .approverCount(autoApprove ? 0 : picked.size())
                .approvedCount(0)
                .rejectedCount(0)
                .createdBy(user.userId())
                .build();
        ticketMapper.insert(t);

        // ⑥ ticket_sql 写 1 行 CREATE TABLE 全文（审批人能看到完整 DDL）
        ticketSqlMapper.insert(TicketSql.builder()
                .ticketId(t.getId())
                .seqNo(1)
                .sqlText(ddl)
                .statementType(StatementType.DDL)
                .stmtClass(StmtClass.NORMAL)
                .targetTable(sanitized)
                .execStatus(ExecStatus.PENDING)
                .build());

        // ⑦ 审批人行 + 状态流转（与 submitExport 同款）
        if (!autoApprove) {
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
                        .auditorKind(kindOf.getOrDefault(uid, AuditorKind.AUDITOR))
                        .seqNo(seq)
                        .status(ApproverStatus.PENDING)
                        .build());
            }
        }
        if (autoApprove) {
            ticketMapper.markApprovedFromDraft(t.getId());
        } else {
            ticketMapper.markSubmitted(t.getId());
        }

        // ⑧ 文件绑定工单（守卫 UPLOADED，一文件一单；绑定失败说明并发已绑定）
        int bound = importFileMapper.bindTicket(file.getId(), t.getId(),
                sp.selectedSheet(), sp.totalRows(), toJson(sp.payloadColumns()));
        if (bound == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "导入文件已被其它工单绑定，请重新上传");
        }

        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.SUBMIT,
                TicketStatus.DRAFT, fresh.getStatus(),
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                autoApprove
                        ? "Excel 导入免审批提交（" + file.getFileName() + " " + sp.totalRows() + " 行）"
                        : "Excel 导入提交审核，勾选 " + picked.size() + " 名审核人（" + file.getFileName()
                        + " " + sp.totalRows() + " 行）");
        return toView(fresh);
    }

    // ==================================================================
    // §3.2 运维操作报备（V14，biz_type='OPS'）
    // ==================================================================

    /**
     * 运维操作报备提交：生成 OPS 工单走会签，审批通过后由 {@link OpsAuditService}
     * 物化 {@code ops_operation_log}（在 {@link #tryFinishApproval} 钩子触发）。
     *
     * <p>与变更工单的差异：无 SQL 判定（等级固定 READ_ONLY）、审批人数固定 1、
     * 不查矩阵、不执行；审核人须全部在平台级运维审核池（V16 池化，
     * opsaudit 权限只控制模块可见，OpsAuditService 强校验池资格）。
     */
    @Transactional
    public TicketView submitOpsApply(LoginUser user, OpsApplyRequest req, String ip) {
        if (req.auditorUserIds() == null || req.auditorUserIds().isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请至少勾选 1 名审核人（须在运维审核池中）");
        }
        List<Long> picked = req.auditorUserIds().stream().distinct().toList();

        // 审核人资格逐个校验（V16 池化：查平台级运维审核池，非权限）
        for (Long uid : picked) {
            if (uid.equals(user.userId())) {
                throw new BizException(ErrorCode.INVALID_PARAM, "不能勾选自己作为审核人");
            }
            if (!opsAuditService.holdsOpsAuditPerm(uid)) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "审核人 " + uid + " 不在运维审核池中，请联系管理员在「审核人配置」添加");
            }
        }

        // 目标库可空（很多操作定位不到库）；传了必须存在
        DsDatasource ds = null;
        if (req.dsId() != null) {
            ds = requireEnabledDs(req.dsId());
        }

        LocalDateTime opTime = parseDateTime(req.opTime());
        if (opTime == null) {
            // 契约 §1.2：可补录，缺省 = 提交时间（留痕清单按 op_time 排序，不能为 null）
            opTime = LocalDateTime.now();
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("opTitle", req.opTitle().trim());
        payload.put("opDesc", req.opDesc().trim());
        payload.put("opSql", req.opSql() == null || req.opSql().isBlank() ? null : req.opSql().trim());
        payload.put("dsId", req.dsId());
        payload.put("opTime", opTime == null ? null : opTime.format(DATE_TIME));
        payload.put("relatedTickets", req.relatedTickets());
        // 申请 IP 随手存快照：归档时工单上下文已拿不到提交时 IP，这是唯一来源
        payload.put("ip", ip);

        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.OPS)
                .dsId(req.dsId())
                .dsNameSnapshot(ds == null ? null : ds.getDsName())
                .dbTypeSnapshot(ds == null ? null : ds.getDbType())
                .title("运维报备：" + req.opTitle().trim())
                .reason(req.opDesc().trim())
                .status(TicketStatus.DRAFT)
                // 运维报备无 SQL 判定：等级固定只读语义；审批人数固定 1（OPS 留痕不查矩阵）
                .stmtClass(StmtClass.READ_ONLY)
                .minApprovers(1)
                .requireOwner(false)
                .isFullTable(false)
                .dangerSnapshot(toJson(Map.of("bizType", "OPS", "minApprovers", 1)))
                .opsPayload(toJson(payload))
                .approverCount(picked.size())
                .approvedCount(0)
                .rejectedCount(0)
                .createdBy(user.userId())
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
                    .auditorKind(AuditorKind.AUDITOR)
                    .seqNo(seq)
                    .status(ApproverStatus.PENDING)
                    .build());
        }

        ticketMapper.markSubmitted(t.getId());

        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.SUBMIT,
                TicketStatus.DRAFT, TicketStatus.PENDING,
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                "运维操作报备提交审核：" + req.opTitle().trim() + "，勾选 " + picked.size() + " 名审核人");
        return toView(fresh);
    }


    /**
     * 查询授权校验（导出场景用：能导的前提是能查）。
     *
     * <p>与 {@link #requireSubmitGrant} 分开是因为语义不同 ——
     * 导出不需要「提交变更」的权限，但必须有「看这批数据」的权限。
     */
    private void requireQueryGrantOrThrow(Long userId, Long dsId, String tableName) {
        List<SysUserDsGrant> grants = grantMapper.selectByUserAndDs(userId, dsId);
        SysUserDsGrant specific = null;
        SysUserDsGrant wildcard = null;
        for (SysUserDsGrant g : grants) {
            if (g.getTableName() == null) {
                continue;
            }
            if ("*".equals(g.getTableName())) {
                wildcard = g;
            } else if (tableName != null && tableName.equalsIgnoreCase(g.getTableName())) {
                specific = g;
            }
        }
        SysUserDsGrant effective = specific != null ? specific : wildcard;
        boolean allowed = effective != null
                && (Boolean.TRUE.equals(effective.getCanQuery()) || Boolean.TRUE.equals(effective.getCanSubmit()));
        if (!allowed) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED,
                    "你对表 " + tableName + " 没有查询授权，无法申请导出");
        }
    }

    /** 逐条写 {@code ticket_sql}（判定快照 + 归一化模板 + hash） */
    private void writeSqlRows(Ticket t, Assessment a, List<SqlParseItem> items) {
        for (int i = 0; i < a.stmts().size(); i++) {
            StmtAssessItem si = a.stmts().get(i);
            SqlParseItem raw = (items != null && i < items.size()) ? items.get(i) : null;
            ticketSqlMapper.insert(TicketSql.builder()
                    .ticketId(t.getId())
                    .seqNo(si.seqNo())
                    .sqlText(si.sqlText())
                    .stmtTemplate(raw == null ? null : raw.template)
                    .stmtHash(raw == null ? null : raw.hash)
                    .statementType(StatementType.valueOf(si.statementType()))
                    .stmtClass(StmtClass.valueOf(si.stmtClass()))
                    .targetTable(si.targetTable())
                    .readTables(toJson(si.readTables()))
                    .whereClause(raw == null ? null : raw.whereClause)
                    .setColumns(raw == null ? null : toJson(raw.judgeDetail.get("setColumns")))
                    .isTautology(si.isTautology())
                    .hasWhere(si.hasWhere())
                    .estAffectedRows(si.estAffectedRows())
                    .estScanRows(null)
                    .dangerRuleCodes(toJson(si.dangerRuleCodes()))
                    .judgeDetail(toJson(si.judgeDetail()))
                    .execStatus(ExecStatus.PENDING)
                    .build());
        }
    }

    // ==================================================================
    // §3.3 草稿（V21，biz_type='CHANGE' 专属）
    // ==================================================================

    /**
     * 保存草稿（新建或覆盖编辑）。
     *
     * <p>草稿只存原始内容（标题 / 原因 / SQL 原文），<b>不跑判定、不校验审核人</b>：
     * SQL 写一半也要能保存，判定链路在「提交草稿」时才完整重跑
     * （与首提同一套 {@link #submit} 逻辑，红线「服务端重做解析」不变）。
     *
     * <p>{@code ticketNo} 为空 = 新建草稿；非空 = 编辑已有草稿（仅本人且仍为 DRAFT）。
     */
    @Transactional
    public TicketView saveDraft(LoginUser user, String ticketNo, DraftSaveRequest req) {
        if (req.dsId() == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "目标数据源不能为空");
        }
        DsDatasource ds = requireEnabledDs(req.dsId());
        requireSubmitGrant(user.userId(), req.dsId(), null);
        String title = req.title() == null ? "" : req.title().trim();
        String reason = req.reason() == null ? "" : req.reason().trim();
        String sql = req.sql() == null ? "" : req.sql().trim();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sql", sql);
        payload.put("multiStatement", req.multi());
        payload.put("delimiter", req.delimiter());

        if (ticketNo == null || ticketNo.isBlank()) {
            // 新建草稿
            Ticket t = Ticket.builder()
                    .ticketNo(nextTicketNo())
                    .bizType(TicketBizType.CHANGE)
                    .dsId(ds.getId())
                    .dsNameSnapshot(ds.getDsName())
                    .dbTypeSnapshot(ds.getDbType())
                    .title(title.isEmpty() ? "未命名草稿" : title)
                    .reason(reason)
                    .status(TicketStatus.DRAFT)
                    .draftPayload(toJson(payload))
                    .expectExecAt(parseDateTime(req.expectExecAt()))
                    .approverCount(0)
                    .approvedCount(0)
                    .rejectedCount(0)
                    .createdBy(user.userId())
                    .build();
            ticketMapper.insert(t);
            return toView(ticketMapper.selectById(t.getId()));
        }

        // 编辑已有草稿：仅本人 + 守卫 DRAFT 行级更新
        Ticket t = requireTicket(ticketNo);
        if (!user.userId().equals(t.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有草稿创建人本人可以编辑");
        }
        if (t.getBizType() != TicketBizType.CHANGE) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "只有变更工单支持草稿编辑");
        }
        String showTitle = title.isEmpty() ? "未命名草稿" : title;
        int updated = ticketMapper.updateDraftContent(t.getId(), showTitle, reason, toJson(payload));
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更（可能已提交），请刷新后重试");
        }
        return toView(ticketMapper.selectById(t.getId()));
    }

    /**
     * 提交草稿：完整重跑判定链路 + 审核人校验 + {@code DRAFT→PENDING}。
     *
     * <p>与首提 {@link #submit} 的唯一区别：工单行已存在（草稿），判定快照与语句明细
     * 此时才写入。提交后草稿内容仍保留在 {@code draft_payload} 作溯源。
     */
    @Transactional
    public TicketView submitDraft(LoginUser user, String ticketNo, SubmitRequest req, String ip, String clientVersion) {
        Ticket t = requireTicket(ticketNo);
        if (!user.userId().equals(t.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有草稿创建人本人可以提交");
        }
        if (t.getBizType() != TicketBizType.CHANGE) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "只有变更工单支持草稿提交");
        }
        if (t.getStatus() != TicketStatus.DRAFT) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "工单当前状态为「" + t.getStatus().getDesc() + "」，只有草稿可以提交");
        }
        DsDatasource ds = requireEnabledDs(t.getDsId());
        requireSubmitGrant(user.userId(), t.getDsId(), null);

        // 提交体优先（前端编辑后的最新值）；未传时回退草稿原文 —— 支持直接在列表上点提交
        String sql = req != null && req.sql() != null && !req.sql().isBlank()
                ? req.sql() : draftSqlOf(t);
        if (sql == null || sql.isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "草稿内没有 SQL，请先编辑补充");
        }
        boolean multi = req != null ? req.multi() : false;
        String delimiter = req != null ? req.delimiter() : null;
        String title = req != null && req.title() != null && !req.title().isBlank() ? req.title().trim() : t.getTitle();
        String reason = req != null && req.reason() != null && !req.reason().isBlank() ? req.reason().trim() : t.getReason();
        List<Long> picked = req == null || req.auditorUserIds() == null ? List.of() : req.auditorUserIds();

        // ① 判定链路（服务端重做解析，与首提同一套）
        AssessResult ar = doAssess(user, ds, sql, multi, delimiter);
        Assessment a = ar.assessment();
        if (a.writeCount() == 0) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "工单内至少需要 1 条变更语句；纯查询请直接在 SQL 工作台执行");
        }

        // 30 秒防重冷却（与首提同口径：只在真正落库后才记窗口）
        String ckey = user.userId() + "|" + t.getDsId() + "|"
                + (a.stmts().isEmpty() ? "" : String.valueOf(a.stmts().get(0).sqlText().hashCode()));
        long now = System.currentTimeMillis();
        Long last = lastSubmitAt.get(ckey);
        if (last != null && now - last < RESUBMIT_COOLDOWN_MS) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS,
                    "30 秒内不能重复提交相同 SQL，请稍后再试");
        }

        // ② 审核人校验（草稿阶段未选，此处全量校验）
        Map<Long, AuditorKind> kindOf = validateApprovers(user, t.getDsId(), picked, a.minApprovers(), a.requireOwner());
        boolean autoApprove = a.minApprovers() == 0;

        // ③ 判定快照写回 + 语句明细 + 审批人 + 状态流转（守卫 DRAFT）
        int rows = ticketMapper.updateSubmitContent(t.getId(),
                a.stmtClass(), a.minApprovers(), a.requireOwner(),
                a.estAffectedRows(), a.estScanRows(), a.isFullTable(),
                toJson(snapshotOf(a)), autoApprove ? 0 : picked.size(),
                req != null ? req.expectExecAt() : null);
        if (rows == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更（可能已提交），请刷新后重试");
        }
        writeSqlRows(t, a, ar.items());
        if (!autoApprove) {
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
                        .auditorKind(kindOf.getOrDefault(uid, AuditorKind.AUDITOR))
                        .seqNo(seq)
                        .status(ApproverStatus.PENDING)
                        .build());
            }
        }
        // 标题 / 原因以提交值为准（草稿标题可能是「未命名草稿」）
        ticketMapper.updateDraftContent(t.getId(), title, reason, t.getDraftPayload());
        if (autoApprove) {
            ticketMapper.markApprovedFromDraft(t.getId());
        } else {
            ticketMapper.markSubmitted(t.getId());
        }

        // 全部校验通过、工单已落库：此时才记防重窗口
        lastSubmitAt.put(ckey, now);

        // ④ 审计（from=DRAFT 的 SUBMIT，时间线里能看到「草稿 → 提交」这一步）
        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.SUBMIT,
                TicketStatus.DRAFT, fresh.getStatus(),
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                (t.getTitle().startsWith("未命名草稿") ? "草稿提交：" + title : "草稿提交：" + t.getTitle())
                        + (autoApprove
                        ? "，免审批直接待执行"
                        : "，勾选 " + picked.size() + " 名审核人"));
        return toView(fresh);
    }

    /** 删除草稿：仅本人 + 仅 DRAFT。物理删除（工单未进过审批链路，无保留价值），审计留痕。 */
    @Transactional
    public TicketView deleteDraft(LoginUser user, String ticketNo) {
        Ticket t = requireTicket(ticketNo);
        if (!user.userId().equals(t.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有草稿创建人本人可以删除");
        }
        if (t.getStatus() != TicketStatus.DRAFT) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "工单当前状态为「" + t.getStatus().getDesc() + "」，只有草稿可以删除");
        }
        // 先审计后删除（工单号与摘要写进 detail，删除后审计是唯一痕迹）
        auditService.recordTicket(t, "DELETE",
                TicketStatus.DRAFT, null,
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                "删除草稿：" + t.getTitle());
        ticketMapper.deleteById(t.getId());
        return null; // 已删除，无可返回视图
    }

    /** 从草稿原文取 SQL（无草稿 / 解析失败返回 null） */
    @SuppressWarnings("unchecked")
    private String draftSqlOf(Ticket t) {
        if (t.getDraftPayload() == null || t.getDraftPayload().isBlank()) {
            return null;
        }
        try {
            Map<String, Object> m = objectMapper.readValue(t.getDraftPayload(),
                    new TypeReference<Map<String, Object>>() {
                    });
            Object v = m.get("sql");
            return v == null ? null : String.valueOf(v);
        } catch (Exception e) {
            return null;
        }
    }

    // ==================================================================
    // §4 工单列表
    // ==================================================================

    /**
     * 工单列表。
     *
     * @param scope {@code mine}（默认）/ {@code pending}（待我审核）/ {@code all}（需 approve 权限）
     */
    public PageResult<TicketListItem> list(LoginUser user, String scope, String status,
                                           Long dsId, String bizType, int page, int size) {
        String sc = (scope == null || scope.isBlank()) ? "mine" : scope.trim();
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        int offset = (p - 1) * s;

        List<Ticket> rows;
        long total;
        if ("pending".equals(sc)) {
            rows = ticketMapper.selectPendingForAuditor(user.userId(), offset, s);
            total = ticketMapper.countPendingForAuditor(user.userId());
        } else {
            Long createdBy = null;
            if ("mine".equals(sc)) {
                createdBy = user.userId();
            } else if (!"all".equals(sc)) {
                throw new BizException(ErrorCode.INVALID_PARAM, "scope 只能是 mine / pending / all");
            } else if (!user.hasPerm(cn.infocenter.security.ClientPerms.APPROVE)) {
                throw new BizException(ErrorCode.PERM_DENIED, "查看全部工单需要审批权限");
            }

            List<TicketStatus> statusList = parseStatuses(status);
            rows = ticketMapper.selectPageFiltered(createdBy, statusList, dsId, bizType, offset, s);
            total = ticketMapper.countPageFiltered(createdBy, statusList, dsId, bizType);
        }

        // myApprovalStatus 批量填充（避免 N+1）
        Map<Long, String> myStatus = new HashMap<>();
        if (!rows.isEmpty()) {
            List<Long> ids = new ArrayList<>();
            for (Ticket t : rows) {
                ids.add(t.getId());
            }
            for (TicketApprover ta : approverMapper.selectByTicketIdsAndUser(ids, user.userId())) {
                myStatus.put(ta.getTicketId(), ta.getStatus() == null ? null : ta.getStatus().name());
            }
        }

        Map<Long, SysUser> submitters = loadUsers(collectCreatedBy(rows));
        Map<Long, String> tiers = loadDsTiers(rows);
        List<TicketListItem> records = new ArrayList<>();
        for (Ticket t : rows) {
            SysUser u = submitters.get(t.getCreatedBy());
            records.add(new TicketListItem(
                    t.getTicketNo(),
                    t.getBizType() == null ? null : t.getBizType().name(),
                    t.getTitle(),
                    t.getDsNameSnapshot(),
                    tiers.get(t.getDsId()),
                    u == null ? null : u.getName(),
                    t.getStatus() == null ? null : t.getStatus().name(),
                    t.getStmtClass() == null ? null : t.getStmtClass().name(),
                    nn(t.getApproverCount()), nn(t.getApprovedCount()), nn(t.getRejectedCount()),
                    myStatus.get(t.getId()),
                    fmt(t.getCreatedAt())));
        }
        return PageResult.of(records, total, p, s);
    }

    // ==================================================================
    // §5 工单详情
    // ==================================================================

    public TicketView detail(LoginUser user, String ticketNo) {
        Ticket t = requireTicket(ticketNo);
        assertVisible(user, t);
        return toView(t);
    }

    // ==================================================================
    // §6 审批
    // ==================================================================

    /**
     * 审批（通过 / 驳回）。
     *
     * <p>驳回即终态：其余 {@code PENDING} 审批人统一转 {@code SKIPPED}，不可再操作。
     */
    @Transactional
    public TicketView approve(LoginUser user, String ticketNo, ApproveRequest req,
                              String ip, String clientVersion) {
        Ticket t = requireTicket(ticketNo);
        /*
         * 审批资格（V16）：普通变更/导出工单仍要求 approve 权限点；
         * 运维报备（OPS）与口径审核（CALIBER）的审核资格 = 平台级审核池成员，
         * 提单时已逐个校验池资格并写入 ticket_approver —— 池成员可能不持 approve，
         * 若这里仍硬卡权限点，「单独赋值审核人」就形同虚设。
         */
        boolean poolApproval = t.getBizType() == TicketBizType.OPS || t.getBizType() == TicketBizType.CALIBER
                || t.getBizType() == TicketBizType.CALC_PARAM || t.getBizType() == TicketBizType.METRIC;
        if (!poolApproval && !user.hasPerm(cn.infocenter.security.ClientPerms.APPROVE)) {
            throw new BizException(ErrorCode.PERM_DENIED, "没有审批权限");
        }
        if (t.getStatus() != TicketStatus.PENDING) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "工单当前状态为 " + t.getStatus().getDesc() + "，不能审批");
        }

        TicketApprover mine = approverMapper.selectByTicketIdAndUser(t.getId(), user.userId());
        if (mine == null) {
            throw new BizException(ErrorCode.PERM_DENIED, "你不是本工单的审批人");
        }
        if (mine.getStatus() != ApproverStatus.PENDING) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "你在本工单的审批状态已是「" + mine.getStatus().getDesc() + "」，不能重复审批");
        }

        String decision = req.decision() == null ? "" : req.decision().trim().toUpperCase(Locale.ROOT);
        boolean approve = "APPROVED".equals(decision);
        boolean reject = "REJECTED".equals(decision);
        if (!approve && !reject) {
            throw new BizException(ErrorCode.INVALID_PARAM, "decision 只能是 APPROVED 或 REJECTED");
        }
        if (reject) {
            if (req.opinion() == null || req.opinion().isBlank()) {
                throw new BizException(ErrorCode.INVALID_PARAM, "驳回必须填写审批意见");
            }
            if (req.rejectReasonCode() == null || req.rejectReasonCode().isBlank()) {
                throw new BizException(ErrorCode.INVALID_PARAM, "驳回必须选择归因（rejectReasonCode）");
            }
        }

        // 行级守卫：只有仍为 PENDING 才能写（防并发双击 / 已审后再审）
        int updated = approverMapper.updateDecisionGuarded(mine.getId(),
                approve ? ApproverStatus.APPROVED : ApproverStatus.REJECTED,
                req.opinion(), reject ? req.rejectReasonCode() : null);
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "该审批已被处理，请刷新后重试");
        }

        int approved = approverMapper.countApproved(t.getId());
        int rejected = approverMapper.countRejected(t.getId());
        ticketMapper.updateApprovalCounters(t.getId(), nn(t.getApproverCount()), approved, rejected);

        if (reject) {
            ticketMapper.updateStatus(t.getId(), TicketStatus.PENDING, TicketStatus.REJECTED);
            int skipped = approverMapper.skipRemaining(t.getId());
            auditService.recordTicket(t, AuditAction.REJECT,
                    TicketStatus.PENDING, TicketStatus.REJECTED,
                    user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                    "驳回：" + req.opinion() + "（归因 " + req.rejectReasonCode() + "）");
            if (skipped > 0) {
                // 跳过事件无工单状态迁移（from/to 均为 null），仅记下被跳过的人数
                auditService.recordTicket(t, AuditAction.SKIP,
                        null, null, null, null, null,
                        OperatorRole.SYSTEM, "其余 " + skipped + " 名审批人因驳回终止而跳过");
            }
        } else {
            tryFinishApproval(t, approved, user);
        }
        return toView(ticketMapper.selectById(t.getId()));
    }

    /** 会签收尾：approvedCount == approverCount 时转 APPROVED */
    private void tryFinishApproval(Ticket t, int approvedCount, LoginUser operator) {
        int need = nn(t.getApproverCount());
        if (approvedCount < need) {
            auditService.recordTicket(t, AuditAction.APPROVE, null, null,
                    operator.userId(), operator.name(), operator.deptName(), operatorRoleOf(operator),
                    "审批通过（" + approvedCount + "/" + need + "）");
            return;
        }
        int updated = ticketMapper.markApproved(t.getId());
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更，请刷新后重试");
        }
        auditService.recordTicket(t, AuditAction.APPROVE,
                TicketStatus.PENDING, TicketStatus.APPROVED,
                operator.userId(), operator.name(), operator.deptName(), operatorRoleOf(operator),
                switch (t.getBizType()) {
                    case OPS -> "会签全部通过（" + approvedCount + "/" + need + "），已归档运维留痕";
                    case CALIBER -> "会签全部通过（" + approvedCount + "/" + need + "），自动落库并推送 OpenMetadata";
                    case CALC_PARAM -> "会签全部通过（" + approvedCount + "/" + need + "），自动落库";
                    case METRIC -> "会签全部通过（" + approvedCount + "/" + need + "），自动发布/回拨指针";
                    default -> "会签全部通过（" + approvedCount + "/" + need + "），等待提交人执行";
                });
        // OPS 工单没有执行环节：审批通过即完成留痕，物化 ops_operation_log（幂等）
        if (t.getBizType() == TicketBizType.OPS) {
            opsAuditService.materializeIfOps(ticketMapper.selectById(t.getId()));
        }
        // CALIBER 工单没有执行环节：审批通过即自动落库/删除 + 推 OM + 留审计（幂等）
        if (t.getBizType() == TicketBizType.CALIBER) {
            govMetricService.applyApprovedTicket(ticketMapper.selectById(t.getId()));
        }
        // CALC_PARAM 工单没有执行环节：审批通过即自动落库 + 留审计（幂等；不推 OM）
        if (t.getBizType() == TicketBizType.CALC_PARAM) {
            govCalcParamService.applyApprovedTicket(ticketMapper.selectById(t.getId()));
        }
        // METRIC 工单没有执行环节：审批通过即自动发布/回拨指针 + 留审计（幂等；OM 推送第 4 期接入）
        if (t.getBizType() == TicketBizType.METRIC) {
            metricRegistryService.applyApprovedTicket(ticketMapper.selectById(t.getId()));
        }
    }

    // ==================================================================
    // §7 取消
    // ==================================================================

    @Transactional
    public TicketView cancel(LoginUser user, String ticketNo, String ip, String clientVersion) {
        Ticket t = requireTicket(ticketNo);
        if (!user.userId().equals(t.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有提交人本人可以取消工单");
        }
        TicketStatus cur = t.getStatus();
        if (cur != TicketStatus.PENDING && cur != TicketStatus.APPROVED) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "工单当前状态为「" + cur.getDesc() + "」，只有待审核 / 待执行可以取消");
        }
        int updated = ticketMapper.updateStatus(t.getId(), cur, TicketStatus.CANCELED);
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更，请刷新后重试");
        }
        auditService.recordTicket(t, AuditAction.CANCEL, cur, TicketStatus.CANCELED,
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user), "提交人取消工单");
        return toView(ticketMapper.selectById(t.getId()));
    }

    // ==================================================================
    // §8.1 执行
    // ==================================================================

    /**
     * 提交人触发执行。
     *
     * <p>先置 {@code EXECUTING}（状态守卫），再执行目标库；无论成功失败都必须落终态 + 审计，
     * 不允许工单卡在 {@code EXECUTING}。
     *
     * <p><b>失败重试</b>：APPROVED 之外也允许 FAILED 直接触发执行 —— 凭证未配置、
     * 目标库临时不可达这类环境问题导致的失败，修好后提交人直接重试即可，
     * 不需要再麻烦一轮会签（重新提审 {@link #resubmit} 仍保留，作为想重走审批的可选路径）。
     */
    public TicketView execute(LoginUser user, String ticketNo, String ip, String clientVersion) {
        Ticket t = requireTicket(ticketNo);
        if (!user.userId().equals(t.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有提交人本人可以触发执行");
        }
        // 导出工单没有 SQL：执行动作是「客户端生成文件」，服务端不代为执行。
        // 若放行会走到「无语句可执行」的失败分支，留下一条误导性的 FAILED 记录。
        // 运维报备（OPS）同理：审批通过即完成留痕，根本没有执行环节（契约 §1.1 要求 40902）。
        if (t.getBizType() == TicketBizType.EXPORT) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "这是导出审批工单，审批通过后请在本机执行导出，再用「记录导出事件」上报结果");
        }
        if (t.getBizType() == TicketBizType.CALIBER) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "这是口径审核工单，没有执行环节——审批通过后系统已自动落库并推送 OpenMetadata");
        }
        if (t.getBizType() == TicketBizType.CALC_PARAM) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "这是计算参数审核工单，没有执行环节——审批通过后系统已自动落库");
        }
        if (t.getBizType() == TicketBizType.OPS) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "这是运维操作报备工单，审批通过即归档留痕，没有执行环节");
        }
        if (t.getBizType() == TicketBizType.METRIC) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "这是指标审核工单，没有执行环节——审批通过后系统已自动发布/回滚");
        }
        // Excel 导入（V24）：异步旁路 —— 状态流转/审计/并发闸门在 ExcelImportExecutor.launch 内完成，
        // 立即返回 EXECUTING 视图，前端轮询 import-progress 接口渲染进度条。
        if (t.getBizType() == TicketBizType.IMPORT) {
            return excelImportExecutor.launch(user, t);
        }
        TicketStatus from = t.getStatus();
        if (from != TicketStatus.APPROVED && from != TicketStatus.FAILED) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "工单当前状态为「" + t.getStatus().getDesc() + "」，只有待执行 / 执行失败可以执行");
        }
        int updated = ticketMapper.markExecuting(t.getId());
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更，请刷新后重试");
        }
        // 失败重试：清空上一轮逐条执行结果（与重新提审同款处理），避免新旧结果混在详情页
        if (from == TicketStatus.FAILED) {
            ticketSqlMapper.resetExecResult(t.getId());
        }
        Ticket executing = ticketMapper.selectById(t.getId());
        auditService.recordTicket(executing, AuditAction.EXECUTE,
                from, TicketStatus.EXECUTING,
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                from == TicketStatus.FAILED
                        ? "失败后重试执行（无需重新审批），批次 " + nn(executing.getExecBatchNo())
                        : "提交人触发执行，批次 " + nn(executing.getExecBatchNo()));

        DsDatasource ds = dsMapper.selectById(t.getDsId());
        List<TicketSql> sqls = ticketSqlMapper.selectByTicketId(t.getId());
        ExecOutcome outcome;
        try {
            if (ds == null) {
                outcome = new ExecOutcome(false, "目标数据源已不存在（dsId=" + t.getDsId() + "）", List.of());
            } else {
                outcome = executor.execute(ds, sqls);
            }
        } catch (Exception e) {
            log.error("工单 {} 执行异常", ticketNo, e);
            outcome = new ExecOutcome(false, "执行异常：" + e.getMessage(), List.of());
        }

        // 逐条回写执行结果；单条回写失败不能影响整单落终态（否则工单会永远卡在 EXECUTING）
        try {
            for (StmtResult r : outcome.results()) {
                ticketSqlMapper.updateExecResult(r.sql().getId(),
                        r.success() ? ExecStatus.SUCCESS
                                : ("SKIPPED".equals(r.errorCode()) ? ExecStatus.SKIPPED : ExecStatus.FAILED),
                        r.success() ? r.affectedRows() : null,
                        r.errorCode(), r.errorMsg(), r.durationMs());
            }
        } catch (Exception e) {
            log.error("工单 {} 回写语句执行结果失败", ticketNo, e);
        }

        // 无论前面发生什么，都必须把工单从 EXECUTING 挪到终态
        ticketMapper.markExecuted(t.getId(), outcome.success(), outcome.errorMsg());
        Ticket done = ticketMapper.selectById(t.getId());
        auditService.recordTicket(done,
                outcome.success() ? AuditAction.EXEC_SUCCESS : AuditAction.EXEC_FAIL,
                TicketStatus.EXECUTING, done.getStatus(),
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                outcome.success()
                        ? "执行成功，共 " + outcome.results().size() + " 条语句"
                        : "执行失败：" + outcome.errorMsg());
        return toView(done);
    }

    // ==================================================================
    // §8.2 重新提审
    // ==================================================================

    /**
     * 执行失败 → 重新提审（V1.4 支持同时修改语句 / 标题 / 原因 / 审核人）。
     *
     * <p>会签全部重置：{@code approvedCount/rejectedCount} 清零、语句执行结果清空；
     * {@code execBatchNo} <b>保留累计</b>（重试次数是可审计事实）。
     *
     * <p><b>三种形态</b>：
     * <ol>
     *   <li>请求体为空 → 旧行为：原语句重走一轮会签，内容一字不改；</li>
     *   <li>带 {@code sql} → 服务端重跑判定（本域红线：不信任客户端结论），
     *       审批人数按<b>新判定</b>校验，新的判定快照与逐条语句写回工单；</li>
     *   <li>带 {@code auditorUserIds} → 全量替换审核人（新 SQL 的审批要求可能已变，
     *       沿用旧名单会留下一单永远满足不了条件的工单）。</li>
     * </ol>
     *
     * <p>旧语句会先摘成一句话写进审计 {@code detail}（见 {@link #sqlDigestOf}）：
     * {@code ticket_sql} 行改完后会被整单重建，不记摘要的话旧 SQL 就再也查不到了。
     */
    @Transactional
    public TicketView resubmit(LoginUser user, String ticketNo, ResubmitRequest req,
                               String ip, String clientVersion) {
        Ticket t = requireTicket(ticketNo);
        if (!user.userId().equals(t.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有提交人本人可以重新提审");
        }
        if (t.getStatus() != TicketStatus.FAILED) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "工单当前状态为「" + t.getStatus().getDesc() + "」，只有执行失败可以重新提审");
        }

        boolean changeSql = req != null && req.hasSql();
        boolean changeApprovers = req != null && req.auditorUserIds() != null;

        // 改语句前先摘一份旧语句摘要：ticket_sql 行马上会被整单重建，不记就查不到了
        String oldSqlDigest = changeSql ? sqlDigestOf(ticketSqlMapper.selectByTicketId(t.getId())) : null;

        // ---------- ① 先把所有校验做完（失败即中止，不留半成品） ----------
        Assessment a = null;
        AssessResult ar = null;
        DsDatasource ds = null;
        /*
         * 防重冷却的 key。
         *
         * <p><b>只在真正提交成功后才记录</b>（见方法末尾）：早先写成"进方法就记"，
         * 结果第一次因「人数不足」被拒之后，用户补好审核人再提交，会撞上自己刚才那次
         * 失败尝试留下的 30 秒窗口，提示「30 秒内不能重复提交相同 SQL」—— 明明什么都没提交成功。
         * 防重的目的是防重复落库，不是防用户改正错误。
         */
        String cooldownKey = null;
        if (changeSql) {
            ds = requireEnabledDs(t.getDsId());
            requireSubmitGrant(user.userId(), ds.getId(), null);

            cooldownKey = "resubmit|" + t.getId() + "|" + req.sql().trim().hashCode();
            long now = System.currentTimeMillis();
            Long last = lastSubmitAt.get(cooldownKey);
            if (last != null && now - last < RESUBMIT_COOLDOWN_MS) {
                throw new BizException(ErrorCode.TOO_MANY_REQUESTS,
                        "30 秒内不能重复提交相同 SQL，请稍后再试");
            }

            ar = doAssess(user, ds, req.sql(), req.multi(), req.delimiter());
            a = ar.assessment();
            if (a.writeCount() == 0) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "工单内至少需要 1 条变更语句；纯查询请直接在 SQL 工作台执行");
            }
        }

        // 新判定（或沿用旧判定）下的审批要求
        int minApprovers = changeSql
                ? a.minApprovers()
                : (t.getMinApprovers() == null ? 0 : t.getMinApprovers());
        boolean requireOwner = changeSql
                ? a.requireOwner()
                : Boolean.TRUE.equals(t.getRequireOwner());
        boolean autoApprove = minApprovers == 0;

        // 审核人名单：优先用请求里传的；没传但改了 SQL 就沿用现有名单（再按新要求校验）
        List<Long> picked;
        if (changeApprovers) {
            picked = req.auditorUserIds() == null ? List.of() : req.auditorUserIds();
        } else if (changeSql) {
            picked = approverMapper.selectByTicketId(t.getId()).stream()
                    .map(TicketApprover::getUserId)
                    .filter(java.util.Objects::nonNull)
                    .toList();
        } else {
            picked = List.of();
        }
        // 人数/Owner/自审/候选池四条规则仍然全部走服务端校验
        Map<Long, AuditorKind> kindOf = validateApprovers(
                user, t.getDsId(), picked, minApprovers, requireOwner);

        // ---------- ② 状态流转 + 内容写回 ----------
        int updated = ticketMapper.markResubmitted(t.getId());
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更，请刷新后重试");
        }

        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更，请刷新后重试");
        }

        if (changeSql) {
            String title = (req.title() == null || req.title().isBlank()) ? t.getTitle() : req.title().trim();
            String reason = (req.reason() == null || req.reason().isBlank()) ? t.getReason() : req.reason().trim();
            int approverCount = autoApprove ? 0 : picked.size();
            int rows = ticketMapper.updateResubmitContent(
                    t.getId(), title, reason,
                    a.stmtClass(), a.minApprovers(), a.requireOwner(),
                    a.estAffectedRows(),
                    a.estScanRows(),
                    a.isFullTable(), toJson(snapshotOf(a)), approverCount);
            if (rows == 0) {
                throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更，请刷新后重试");
            }
            // 语句整单重建（条数可能增减，逐条对位更新会残留或串位）
            ticketSqlMapper.deleteByTicketId(t.getId());
            writeSqlRows(t, a, ar.items());
        }

        // 审批人：改了语句或显式给了名单 → 全量替换；否则沿用旧人只重置状态
        if (changeSql || changeApprovers) {
            approverMapper.deleteByTicketId(t.getId());
            if (!autoApprove) {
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
                            .auditorKind(kindOf.getOrDefault(uid, AuditorKind.AUDITOR))
                            .seqNo(seq)
                            .status(ApproverStatus.PENDING)
                            .build());
                }
            }
        } else {
            approverMapper.resetAllToPending(t.getId());
        }

        // 执行结果清空（改了语句时新行本来就是 PENDING，这句对它们是幂等空操作）
        ticketSqlMapper.resetExecResult(t.getId());

        // 全部校验通过、已真正落库：此时才记防重窗口（见上方 cooldownKey 注释）
        if (cooldownKey != null) {
            lastSubmitAt.put(cooldownKey, System.currentTimeMillis());
        }

        // 新判定免审批 → 直接进待执行（与首次提单口径一致）
        if (autoApprove) {
            ticketMapper.markApproved(t.getId());
        }

        // ---------- ③ 审计 ----------
        // 改了语句时把新旧语句摘要都写进 detail：ticket_sql 行已整单重建，
        // 不记摘要的话「改之前是什么」就再也查不到了（审计对不上是安全事件）。
        String newSqlDigest = changeSql ? sqlDigestOf(ticketSqlMapper.selectByTicketId(t.getId())) : null;
        StringBuilder detail = new StringBuilder();
        if (!changeSql && !changeApprovers) {
            detail.append("执行失败后重新提审，会签重置，等待审批");
        } else {
            detail.append("执行失败后重新提审");
            if (changeSql) {
                detail.append("（已修改语句）");
            }
            if (changeApprovers) {
                detail.append("（已更换审核人，").append(picked.size()).append(" 人）");
            }
            detail.append(autoApprove ? "；新判定免审批，直接进入待执行" : "；会签重置，等待审批");
        }
        if (changeSql) {
            detail.append("；语句 ").append(oldSqlDigest).append(" → ").append(newSqlDigest)
                    .append("，新判定 minApprovers=").append(minApprovers)
                    .append(requireOwner ? " + Owner" : "");
        }
        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(t, AuditAction.RESUBMIT, TicketStatus.FAILED, fresh.getStatus(),
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user), detail.toString());
        return toView(fresh);
    }

    /**
     * 语句行摘要（审计用）：每条模板前 40 字符。
     *
     * <p>为什么不用全文：{@code audit_change_log.detail} 只有 500 字，
     * 一条多语句工单塞全文会直接被截断，反而看不出改了什么；
     * 完整 SQL 的归属是 {@code ticket_sql}，这里只用于「新旧对比」定位。
     */
    private String sqlDigestOf(List<TicketSql> rows) {
        if (rows == null || rows.isEmpty()) {
            return "(空)";
        }
        StringBuilder sb = new StringBuilder("[");
        for (TicketSql r : rows) {
            if (sb.length() > 1) {
                sb.append(", ");
            }
            String tpl = r.getStmtTemplate() == null ? r.getSqlText() : r.getStmtTemplate();
            sb.append(tpl == null ? "?" : tpl.substring(0, Math.min(40, tpl.length())));
        }
        return sb.append("]").toString();
    }

    // ==================================================================
    // §8.3 撤销语句放行
    // ==================================================================

    /**
     * 撤销该工单带来的「语句放行」资格。
     *
     * <p><b>不改变工单状态</b> —— 撤销的是「以后同样模板可免审」的资格，
     * 不是工单本身。已 {@code SUCCESS} 的工单同样可撤（防「批过一次长期能跑」）。
     */
    @Transactional
    public TicketView revokeWhitelist(LoginUser user, String ticketNo, String reason,
                                      String ip, String clientVersion) {
        if (!user.hasPerm(cn.infocenter.security.ClientPerms.CFG)) {
            throw new BizException(ErrorCode.PERM_DENIED, "撤销语句放行需要系统参数权限（管理员）");
        }
        Ticket t = requireTicket(ticketNo);
        // 幂等：已撤销过不再覆盖 revoked_at / revoked_by
        ticketMapper.markRevoked(t.getId(), user.userId());
        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.REVOKE, fresh.getStatus(), fresh.getStatus(),
                user.userId(), user.name(), user.deptName(), operatorRoleOf(user),
                "撤销语句放行" + (reason == null || reason.isBlank() ? "" : "：" + reason));
        return toView(fresh);
    }

    // ==================================================================
    // §9 流转时间线
    // ==================================================================

    /** 时间线数据源为 {@code audit_change_log}（category='TICKET'），无需 JOIN */
    public List<FlowItem> flow(LoginUser user, String ticketNo) {
        Ticket t = requireTicket(ticketNo);
        assertVisible(user, t);
        List<AuditChangeLog> logs = changeLogMapper.listByBiz(AuditBizType.TICKET, t.getId());
        List<FlowItem> out = new ArrayList<>();
        for (AuditChangeLog l : logs) {
            out.add(new FlowItem(
                    l.getSeqNo() == null ? 0 : l.getSeqNo(),
                    fmt(l.getEventTime()),
                    l.getAction(),
                    l.getUserName(),
                    l.getOperatorRole() == null ? null : l.getOperatorRole().name(),
                    l.getFromValue(), l.getToValue(),
                    l.getDetail(), parseJsonOrNull(l.getExtra())));
        }
        return out;
    }

    // ==================================================================
    // 内部：数据装载 / 校验 / 视图装配
    // ==================================================================

    private Ticket requireTicket(String ticketNo) {
        Ticket t = ticketMapper.selectByNo(ticketNo);
        if (t == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "工单不存在：" + ticketNo);
        }
        return t;
    }

    private DsDatasource requireEnabledDs(Long dsId) {
        DsDatasource ds = dsMapper.selectById(dsId);
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在");
        }
        if (ds.getStatus() != DsStatus.ENABLED) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED, "数据源已停用，暂不可提交或查询");
        }
        return ds;
    }

    /**
     * 授权闸门：{@code can_submit} 校验。
     *
     * <p>表名非空时<b>具体表行优先</b>于 {@code *} 行 —— 管理员给某人开了整库但单表收紧时，
     * 表级配置必须赢。
     */
    private void requireSubmitGrant(Long userId, Long dsId, String tableName) {
        List<SysUserDsGrant> grants = grantMapper.selectByUserAndDs(userId, dsId);
        SysUserDsGrant specific = null;
        SysUserDsGrant wildcard = null;
        for (SysUserDsGrant g : grants) {
            if (g.getTableName() == null) {
                continue;
            }
            if ("*".equals(g.getTableName())) {
                wildcard = g;
            } else if (tableName != null && tableName.equalsIgnoreCase(g.getTableName())) {
                specific = g;
            }
        }
        SysUserDsGrant effective = specific != null ? specific : wildcard;
        if (effective == null || !Boolean.TRUE.equals(effective.getCanSubmit())) {
            String which = tableName == null ? "该数据源" : "表 " + tableName;
            throw new BizException(ErrorCode.DATASOURCE_DENIED,
                    "你对" + which + "没有提交工单的权限，请联系管理员授权");
        }
    }

    /** 详情可见性：提交人 / 被勾选审批人 / 持有 approve 权限者 */
    private void assertVisible(LoginUser user, Ticket t) {
        if (user.userId().equals(t.getCreatedBy())) {
            return;
        }
        if (user.hasPerm(cn.infocenter.security.ClientPerms.APPROVE)) {
            return;
        }
        TicketApprover ta = approverMapper.selectByTicketIdAndUser(t.getId(), user.userId());
        if (ta != null) {
            return;
        }
        throw new BizException(ErrorCode.PERM_DENIED, "你没有查看该工单的权限");
    }

    private OperatorRole operatorRoleOf(LoginUser user) {
        if (user.hasPerm(cn.infocenter.security.ClientPerms.USERMGR)
                || user.hasPerm(cn.infocenter.security.ClientPerms.CFG)) {
            return OperatorRole.ADMIN;
        }
        if (user.hasPerm(cn.infocenter.security.ClientPerms.APPROVE)) {
            return OperatorRole.AUDITOR;
        }
        return OperatorRole.USER;
    }

    /** 工单号：T + yyyyMMdd + 6 位序号（并发下重算，最多 5 次） */
    private String nextTicketNo() {
        String prefix = "T" + LocalDate.now().format(TICKET_NO_DATE);
        for (int attempt = 0; attempt < 5; attempt++) {
            long n = ticketMapper.selectCountByNoPrefix(prefix);
            String candidate = prefix + String.format("%06d", n + 1 + attempt);
            if (ticketMapper.selectByNo(candidate) == null) {
                return candidate;
            }
        }
        // 极端并发兜底：退化为纳秒后缀，长度仍在列宽内
        return prefix + String.format("%06d", System.nanoTime() % 1_000_000);
    }

    private Map<Long, SysUser> loadUsers(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<Long> distinct = new ArrayList<>(new LinkedHashSet<>(ids));
        List<SysUser> users = sysUserMapper.selectByIds(distinct);
        Map<Long, SysUser> map = new HashMap<>();
        if (users != null) {
            for (SysUser u : users) {
                map.put(u.getId(), u);
            }
        }
        return map;
    }

    /**
     * 批量取数据源分级（dsId → L1/L2/L3）。
     *
     * <p>工单表只存了 {@code ds_name_snapshot}，没存 tier 快照；列表要显示分级
     * 只能按 {@code ds_id} 实时关联。库已被删掉时返回 null（前端显示 —，不猜）。
     */
    private Map<Long, String> loadDsTiers(List<Ticket> rows) {
        // 必须是可变 Map：OPS 运维报备工单的 ds_id 可以为 null，
        // Map.of() 返回的不可变 Map 在 get(null) 时会抛 NPE（列表整页 500）
        if (rows == null || rows.isEmpty()) {
            return new HashMap<>();
        }
        List<Long> dsIds = rows.stream()
                .map(Ticket::getDsId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (dsIds.isEmpty()) {
            return new HashMap<>();
        }
        List<DsDatasource> dss = dsMapper.selectByIds(dsIds);
        if (dss == null || dss.isEmpty()) {
            return new HashMap<>();
        }
        Map<Long, String> map = new HashMap<>();
        for (DsDatasource ds : dss) {
            map.put(ds.getId(), ds.getTier() == null ? null : ds.getTier().name());
        }
        return map;
    }

    /** 单个数据源的分级（详情页用；库不存在时 null） */
    private String tierOf(Long dsId) {
        if (dsId == null) {
            return null;
        }
        DsDatasource ds = dsMapper.selectById(dsId);
        return ds == null || ds.getTier() == null ? null : ds.getTier().name();
    }

    private List<Long> collectCreatedBy(List<Ticket> rows) {
        List<Long> ids = new ArrayList<>();
        for (Ticket t : rows) {
            if (t.getCreatedBy() != null) {
                ids.add(t.getCreatedBy());
            }
        }
        return ids;
    }

    /** 公有视图包装：同包外的 GovMetricService（口径工单返回 TicketView）复用 */
    public TicketView toViewPublic(Ticket t) {
        return toView(t);
    }

    /** 组装详情视图（含审批人、语句明细） */
    private TicketView toView(Ticket t) {        List<TicketApprover> approvers = approverMapper.selectByTicketId(t.getId());
        List<TicketSql> sqls = ticketSqlMapper.selectByTicketId(t.getId());

        Map<Long, SysUser> users = loadUsers(collectApproverIds(approvers, t.getCreatedBy()));

        List<ApproverItem> approverItems = new ArrayList<>();
        for (TicketApprover a : approvers) {
            approverItems.add(new ApproverItem(
                    a.getUserId(), a.getUserNameSnapshot(), a.getDeptNameSnapshot(),
                    a.getAuditorKind() == null ? null : a.getAuditorKind().name(),
                    nn(a.getSeqNo()),
                    a.getStatus() == null ? null : a.getStatus().name(),
                    a.getOpinion(), a.getRejectReasonCode(), fmt(a.getActedAt())));
        }

        List<TicketSqlItem> sqlItems = new ArrayList<>();
        for (TicketSql s : sqls) {
            sqlItems.add(new TicketSqlItem(
                    nn(s.getSeqNo()), s.getSqlText(), s.getStmtTemplate(),
                    s.getStatementType() == null ? null : s.getStatementType().name(),
                    s.getStmtClass() == null ? null : s.getStmtClass().name(),
                    s.getTargetTable(),
                    Boolean.TRUE.equals(s.getHasWhere()), Boolean.TRUE.equals(s.getIsTautology()),
                    judgeDetailFlag(s.getJudgeDetail(), "whereNotApplicable"),
                    judgeDetailText(s.getJudgeDetail(), "securityLevel"),
                    s.getEstAffectedRows(), s.getEstScanRows(),
                    toStringList(s.getDangerRuleCodes()),
                    s.getExecStatus() == null ? null : s.getExecStatus().name(),
                    s.getAffectedRows(), s.getErrorCode(), s.getErrorMsg(),
                    fmt(s.getExecutedAt()), s.getDurationMs()));
        }

        SysUser submitter = users.get(t.getCreatedBy());
        UserSnapshot sub = new UserSnapshot(t.getCreatedBy(),
                submitter == null ? null : submitter.getName(),
                submitter == null ? null : submitter.getDeptName());

        return new TicketView(
                t.getTicketNo(),
                t.getBizType() == null ? null : t.getBizType().name(),
                t.getDsId(), t.getDsNameSnapshot(), tierOf(t.getDsId()),
                t.getDbTypeSnapshot() == null ? null : t.getDbTypeSnapshot().name(),
                t.getTitle(), t.getReason(),
                t.getStatus() == null ? null : t.getStatus().name(),
                sub,
                t.getStmtClass() == null ? null : t.getStmtClass().name(),
                nn(t.getMinApprovers()), Boolean.TRUE.equals(t.getRequireOwner()),
                t.getEstAffectedRows(), t.getEstScanRows(), Boolean.TRUE.equals(t.getIsFullTable()),
                parseJsonOrNull(t.getDangerSnapshot()),
                parseJsonOrNull(t.getExportPayload()),
                // 申请内容快照（OPS / CALIBER / CALC_PARAM 才有值）：口径审核工单没有 ticket_sql 行，
                // 审核人要在工单界面看到「改前 → 改后」只能靠这份快照
                parseJsonOrNull(t.getOpsPayload()),
                TicketStatus.DRAFT.equals(t.getStatus()) ? parseJsonOrNull(t.getDraftPayload()) : null,
                parseJsonOrNull(t.getImportPayload()),
                fmt(t.getExpectExecAt()), fmt(t.getSubmittedAt()), fmt(t.getApprovedAt()),
                fmt(t.getExecutedAt()), nn(t.getExecBatchNo()),
                fmt(t.getRevokedAt()), t.getRevokedBy(), t.getErrorMsg(),
                approverItems, sqlItems, fmt(t.getCreatedAt()), fmt(t.getUpdatedAt()));
    }

    private List<Long> collectApproverIds(List<TicketApprover> list, Long createdBy) {
        List<Long> ids = new ArrayList<>();
        if (createdBy != null) {
            ids.add(createdBy);
        }
        for (TicketApprover a : list) {
            if (a.getUserId() != null) {
                ids.add(a.getUserId());
            }
        }
        return ids;
    }

    /** 判定快照：整单结论 + 逐条摘要，落 {@code ticket.danger_snapshot} */
    private Map<String, Object> snapshotOf(Assessment a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stmtClass", a.stmtClass());
        m.put("stmtCount", a.stmtCount());
        m.put("minApprovers", a.minApprovers());
        m.put("requireOwner", a.requireOwner());
        m.put("isFullTable", a.isFullTable());
        m.put("dangerRuleCodes", a.dangerRuleCodes());
        m.put("whitelistHit", a.whitelistHit());
        m.put("writeCount", a.writeCount());
        List<Map<String, Object>> items = new ArrayList<>();
        for (StmtAssessItem s : a.stmts()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("seqNo", s.seqNo());
            one.put("statementType", s.statementType());
            one.put("stmtClass", s.stmtClass());
            one.put("targetTable", s.targetTable());
            one.put("hasWhere", s.hasWhere());
            one.put("isTautology", s.isTautology());
            one.put("dangerRuleCodes", s.dangerRuleCodes());
            items.add(one);
        }
        m.put("stmts", items);
        return m;
    }

    private List<TicketStatus> parseStatuses(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        List<TicketStatus> out = new ArrayList<>();
        for (String s : status.split(",")) {
            String v = s.trim();
            if (v.isEmpty()) {
                continue;
            }
            try {
                out.add(TicketStatus.valueOf(v.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new BizException(ErrorCode.INVALID_PARAM, "未知的工单状态：" + v);
            }
        }
        return out.isEmpty() ? null : out;
    }

    private LocalDateTime parseDateTime(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.trim(), DATE_TIME);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "时间格式须为 yyyy-MM-dd HH:mm:ss，收到：" + text);
        }
    }

    private String fmt(LocalDateTime t) {
        return t == null ? null : t.format(DATE_TIME);
    }

    private int nn(Integer v) {
        return v == null ? 0 : v;
    }

    private String toJson(Object o) {
        if (o == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            log.warn("JSON 序列化失败：{}", e.getMessage());
            return null;
        }
    }

    private Object parseJsonOrNull(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Object>() {
            });
        } catch (Exception e) {
            // 历史数据可能是非 JSON 文本：原样返回，不要丢信息
            return json;
        }
    }

    /** 从 judge_detail JSON 取布尔标记（不存在 / 解析失败返回 false） */
    private boolean judgeDetailFlag(String judgeDetailJson, String key) {
        Map<String, Object> m = judgeDetailMap(judgeDetailJson);
        return m != null && Boolean.TRUE.equals(m.get(key));
    }

    /** 从 judge_detail JSON 取字符串标记（如 securityLevel） */
    private String judgeDetailText(String json, String key) {
        Map<String, Object> m = judgeDetailMap(json);
        Object v = m == null ? null : m.get(key);
        return v == null ? null : String.valueOf(v);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> judgeDetailMap(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> toStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }
}
