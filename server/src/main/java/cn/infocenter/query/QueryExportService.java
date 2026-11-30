package cn.infocenter.query;

import cn.infocenter.audit.AuditRetention;
import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.AuditExportLog;
import cn.infocenter.domain.entity.AuditQueryLog;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SysUserDsGrant;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.enums.*;
import cn.infocenter.mapper.*;
import cn.infocenter.query.dto.QueryDtos.*;
import cn.infocenter.query.dto.QueryRequests.*;
import cn.infocenter.security.LoginUser;
import cn.infocenter.ticket.TicketService;
import cn.infocenter.ticket.assess.SqlAssessor;
import cn.infocenter.ticket.assess.SqlParseItem;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 查询与导出管控服务（S4，6 个接口）。
 *
 * <p><b>四条模型红线</b>（契约 §1）：
 * <ol>
 *   <li><b>服务端是唯一 SQL 执行方</b> —— SELECT 也由服务端用 {@code RO_READONLY} 代执行，
 *       客户端零直连；</li>
 *   <li><b>服务端重做解析</b> —— 请求体不收语句类型，混入写语句整批拒绝；</li>
 *   <li><b>审计 append-only</b> —— 只写不删，被拒的导出也要留痕；</li>
 *   <li><b>两条时间字段</b> —— {@code eventTime}（行为发生）与 {@code createdAt}（入库）分开记，
 *       断网补报时两者可差数小时。</li>
 * </ol>
 */
@Service
public class QueryExportService {

    private static final Logger log = LoggerFactory.getLogger(QueryExportService.class);

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 查询超时上限（秒）：客户端传更大也按此处理 */
    private static final int MAX_TIMEOUT_SEC = 30;
    /** 返回行数上限：客户端传更大也按此处理 */
    private static final int MAX_ROWS_LIMIT = 10_000;
    private static final int DEFAULT_TIMEOUT_SEC = 30;
    private static final int DEFAULT_MAX_ROWS = 1_000;

    /** 成本熔断：EXPLAIN 预估扫描行数超过此值需二次确认 */
    private static final long SCAN_ROWS_THRESHOLD = 1_000_000L;
    /** 确认 token 有效期 */
    private static final long TOKEN_TTL_MS = 5 * 60 * 1000L;
    /** 单工单语句数上限（与变更工单口径一致，R4） */
    private static final int MAX_STMT_COUNT = 10;

    /** 查询历史 SQL 文本截断长度 */
    private static final int HISTORY_SQL_PREVIEW = 200;

    private final QueryExecutor queryExecutor;
    private final DsDatasourceMapper dsMapper;
    private final SysUserDsGrantMapper grantMapper;
    private final AuditQueryLogMapper queryLogMapper;
    private final AuditExportLogMapper exportLogMapper;
    private final TicketMapper ticketMapper;
    private final TicketService ticketService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    /**
     * 单用户并发占位（FR-3.9 并发限 1）。
     *
     * <p>用 {@code AtomicBoolean} 而非计数：同一用户同时只允许 1 条查询在跑，
     * 第二条直接 42901，不排队（排队会让用户以为卡住）。
     *
     * <p><b>已知限制</b>：进程内状态，重启清零、多实例不同步。生产需换 Redis 分布式锁。
     */
    private final Map<Long, AtomicBoolean> running = new ConcurrentHashMap<>();

    /** 成本熔断确认 token：token → (userId, dsId, sqlHash, expireAt) */
    private final Map<String, ConfirmToken> confirmTokens = new ConcurrentHashMap<>();

    private final SecureRandom random = new SecureRandom();

    /** 熔断确认令牌载荷 */
    private record ConfirmToken(Long userId, Long dsId, String sqlHash, long expireAt) {
    }

    public QueryExportService(QueryExecutor queryExecutor,
                              DsDatasourceMapper dsMapper,
                              SysUserDsGrantMapper grantMapper,
                              AuditQueryLogMapper queryLogMapper,
                              AuditExportLogMapper exportLogMapper,
                              TicketMapper ticketMapper,
                              TicketService ticketService,
                              AuditService auditService,
                              ObjectMapper objectMapper,
                              cn.infocenter.ticket.assess.SecLevelRule secLevelRule) {
        this.queryExecutor = queryExecutor;
        this.dsMapper = dsMapper;
        this.grantMapper = grantMapper;
        this.queryLogMapper = queryLogMapper;
        this.exportLogMapper = exportLogMapper;
        this.ticketMapper = ticketMapper;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.secLevelRule = secLevelRule;
    }

    /** 表级安全分级判定入口（敏感表跨中心查询/导出拦截用） */
    private final cn.infocenter.ticket.assess.SecLevelRule secLevelRule;

    // ==================================================================
    // §2.1 执行查询
    // ==================================================================

    /**
     * 服务端代执行 SELECT。
     *
     * <p>执行链路严格按契约 §2.1 顺序：授权闸门 → 解析（只放 SELECT）→ 成本熔断 →
     * 用只读账号执行 → 写审计 → 慢查询标记。
     */
    public QueryResult run(LoginUser user, RunQueryRequest req, String ip) {
        DsDatasource ds = requireEnabledDs(req.dsId());
        requireQueryGrant(user.userId(), req.dsId(), null);

        // ② 解析：全部语句必须是 SELECT（服务端重做，不信客户端结论）
        List<SqlParseItem> items = SqlAssessor.parse(req.sql(), null, false);
        if (items.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "SQL 不能为空");
        }
        if (items.size() > MAX_STMT_COUNT) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "单次查询不能超过 " + MAX_STMT_COUNT + " 条语句，当前 " + items.size() + " 条");
        }
        for (SqlParseItem it : items) {
            // R7 必须先判：CALL / EXEC 可能是「解析失败 + 文本层识别」得到的 OTHER，
            // 先判语法错误会把它说成「SQL 写错了」，掩盖「存储过程不允许」这个真正原因。
            if (it.callLike || it.dangerRuleCodes.contains("R7")) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "第 " + it.seqNo + " 条为存储过程或动态 SQL，查询通道不允许执行");
            }
            /*
             * 语法错误要单独提示。
             *
             * 解析失败时 statementType 兜底为 OTHER，若沿用下面「变更语句请走工单」，
             * 用户会以为自己写的是写操作 —— 实际是 SQL 写得不对（如 `SELECT 100 *` 缺操作数），
             * 往「去提工单」引导完全是错方向。
             */
            if (it.parseFailed) {
                // 按目标库给出「取前 N 行」的写法差异提示：这是最常见的踩坑点
                // （SQL Server 用 TOP、MySQL 用 LIMIT，写成 `SELECT 100 *` 一律是语法错误）
                String hint = ds.getDbType() == DbType.SQLSERVER
                        ? "SQL Server 取前 N 行请写 SELECT TOP 100 * FROM 表名"
                        : "MySQL 取前 N 行请写 SELECT * FROM 表名 LIMIT 100";
                // 解析器原始异常是多行英文，只取首行关键片段附在末尾，主要信息在 hint
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "第 " + it.seqNo + " 条 SQL 语法无法解析，请检查后重试（" + hint + "）"
                                + firstLine(it.judgeDetail.get("reason")));
            }
            if (it.statementType != StatementType.SELECT) {
                // 混入任何非 SELECT 都整批拒绝 —— 不做「过滤掉写语句、只执行 SELECT」的静默降级。
                // 附带跳转上下文（V1.3）：客户端据此在拦截提示上直接给「去提工单」按钮，
                // 并带着这个库 + 这段 SQL 跳过去，省掉「再手选一遍库」的重复劳动。
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "查询通道只接受 SELECT 语句，第 " + it.seqNo + " 条是 "
                                + it.statementType + "；变更语句请走工单（提交变更工单）")
                        .withData(jumpContext("WRITE_IN_QUERY", ds, it.targetTable, null));
            }
            // 每条 SELECT 也要有该表的查询授权（表级收紧优先于 * 行）
            if (it.targetTable != null && !"unknown".equals(it.targetTable)) {
                requireQueryGrant(user.userId(), req.dsId(), it.targetTable);
            }
            // 敏感表跨中心拦截：非本中心成员查询 L2+ 表 → 42203 引导提工单（V12）。
            // data 携带跳转上下文（V1.4）：客户端拦截提示上点「去提工单」时，
            // 建单页据此预填数据源（继承当前库）与表名，不用用户手选。
            cn.infocenter.domain.entity.SecTableLevel secRow =
                    secLevelRule.find(req.dsId(), ds.getDbName(), it.targetTable);
            if (secRow != null
                    && !cn.infocenter.ticket.assess.SecLevelRule.isInternalUser(secRow, user.centerName())
                    && secRow.getSecurityLevel() != null
                    && secRow.getSecurityLevel().rank() >= cn.infocenter.domain.enums.SecurityLevel.L2.rank()) {
                // 跨中心访问敏感表：带跳转上下文（含表级分级），客户端可展示「表 xx 为 xx 级」
                throw new BizException(ErrorCode.HIGH_RISK_BLOCKED,
                        "表 " + it.targetTable + " 为" + secRow.getSecurityLevel().getDesc()
                                + "数据（" + secRow.getSecurityLevel() + "），跨部门获取需提交审批工单")
                        .withData(jumpContext("SEC_LEVEL_CROSS_CENTER", ds, it.targetTable,
                                secRow.getSecurityLevel().name()));
            }
        }

        int timeoutSec = clamp(req.timeoutSec(), 1, MAX_TIMEOUT_SEC, DEFAULT_TIMEOUT_SEC);
        int maxRows = clamp(req.maxRows(), 1, MAX_ROWS_LIMIT, DEFAULT_MAX_ROWS);
        String sqlOne = String.join(";\n", items.stream().map(i -> i.sqlText).toList());

        // ③ 成本熔断：预估扫描行数（本期不连 EXPLAIN，改用「语句特征 + 无 WHERE」近似，
        //    见 checkCostConfirm 注释）
        checkCostConfirm(user, req);

        // ④ 并发限 1：占位失败直接 42901，不排队
        AtomicBoolean slot = running.computeIfAbsent(user.userId(), k -> new AtomicBoolean(false));
        if (!slot.compareAndSet(false, true)) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS,
                    "你已有查询正在执行，请等待完成后再发起（单用户并发限 1）");
        }

        QueryExecutor.Outcome outcome;
        try {
            outcome = queryExecutor.query(ds, sqlOne, timeoutSec, maxRows);
        } finally {
            slot.set(false);
        }

        // ⑤ 写审计：无论成功失败都记（失败也是「有人尝试查了」）
        Long logId = writeQueryLog(user, ds, items, outcome, ip);

        if (!outcome.success()) {
            // 目标库不可达 / 凭证缺失等：50000，msg 已含可读原因
            throw new BizException(ErrorCode.INTERNAL_ERROR, outcome.errorMsg());
        }

        // ⑥ 慢查询标记已在落库时写入 is_slow
        return new QueryResult(outcome.cols(), outcome.rows(), outcome.rows().size(),
                outcome.durationMs(), outcome.truncated(),
                outcome.durationMs() > QueryExecutor.SLOW_THRESHOLD_MS, logId);
    }

    /**
     * 成本熔断判定。
     *
     * <p><b>本期近似策略</b>：真实的扫描行数预估依赖 {@code EXPLAIN}，而 EXPLAIN 必须连目标库 ——
     * 判定阶段连库会让「被熔断的请求」也产生一次真实连接。因此本期用<b>语句特征近似</b>：
     * <ul>
     *   <li>含 {@code WHERE} 且有具体过滤 → 不熔断（有裁剪条件，风险可控）；</li>
     *   <li>无 {@code WHERE} / 谓词恒真（全表扫描）→ 视为高成本，需二次确认。</li>
     * </ul>
     * 这与 R1（无 WHERE 或恒真）口径一致，不需要额外的规则集。
     *
     * <p>token 一次性：校验通过后立即移除，防止重放；5 分钟过期。
     */
    private void checkCostConfirm(LoginUser user, RunQueryRequest req) {
        // 清理过期 token（顺带做，避免 Map 无限膨胀）
        long now = System.currentTimeMillis();
        confirmTokens.entrySet().removeIf(e -> e.getValue().expireAt() < now);

        String sqlHash = sha256(String.valueOf(req.sql()).trim());
        boolean needsConfirm = false;
        long estScanRows = 0;

        // 系统对象查询（查表清单、看索引）不计入熔断：元数据表行数极少，扫全表代价可忽略
        boolean sysOnly = isSystemObjectQuery(req.sql());
        // 自带行数限制的查询（LIMIT / TOP / FETCH FIRST）：取够行数即停，不算全表扫描
        boolean rowLimited = hasRowLimit(req.sql());

        for (SqlParseItem it : SqlAssessor.parse(req.sql(), null, false)) {
            if (it.statementType != StatementType.SELECT) {
                continue;
            }
            if (sysOnly || rowLimited) {
                continue;
            }
            // 无 WHERE 或谓词恒真 = 全表扫描
            if (!it.hasWhere || it.isTautology) {
                needsConfirm = true;
                estScanRows = Math.max(estScanRows, SCAN_ROWS_THRESHOLD + 1);
            }
        }

        if (!needsConfirm) {
            return;
        }

        // 带 token 且匹配 → 放行（一次性）
        String given = req.confirmToken();
        if (given != null && !given.isBlank()) {
            ConfirmToken ct = confirmTokens.get(given);
            if (ct != null
                    && ct.userId().equals(user.userId())
                    && ct.dsId().equals(req.dsId())
                    && ct.sqlHash().equals(sqlHash)
                    && ct.expireAt() >= now) {
                confirmTokens.remove(given);
                return;
            }
            throw new BizException(ErrorCode.HIGH_RISK_BLOCKED,
                    "确认令牌无效或已过期（5 分钟有效且只能用一次），请重新发起查询以获取新令牌");
        }

        // 首次熔断：下发 token
        String token = newToken();
        confirmTokens.put(token, new ConfirmToken(user.userId(), req.dsId(), sqlHash, now + TOKEN_TTL_MS));
        throw new BizException(ErrorCode.HIGH_RISK_BLOCKED,
                "该查询没有 WHERE 过滤（全表扫描，预估扫描行数 > " + SCAN_ROWS_THRESHOLD
                        + "），请确认后携确认令牌重发；建议加上 WHERE / LIMIT 缩小范围")
                .withData(Map.of(
                        "confirmRequired", true,
                        "estScanRows", estScanRows,
                        "confirmToken", token,
                        "expireInSec", TOKEN_TTL_MS / 1000));
    }

    /**
     * 判断是不是「系统对象」查询（元数据视图 / 系统表），这类不计入成本熔断。
     *
     * <p>为什么必须排除：成本熔断的目的是防止「全表扫描拖垮业务库」，
     * 而 {@code sys.tables} / {@code INFORMATION_SCHEMA} 这类元数据对象只有几十到几千行，
     * 扫全表的代价可忽略。不排除的话连「看看这个库有哪些表」都会被 42203 拦住 ——
     * 用户打开工作台第一件事就卡住，功能直接不可用。
     *
     * <p><b>为什么匹配原始 SQL 而不是解析后的 targetTable</b>：
     * 判定内核的 {@code tableName()} 会剥掉 schema 前缀（{@code sys.tables} → {@code tables}），
     * 单看表名就分不清「业务表 tables」和「系统视图 sys.tables」。原始 SQL 里的
     * 全限定名才是可靠依据。
     *
     * <p>MySQL 与 SQL Server 的系统对象前缀不同，这里统一小写匹配，两种方言共用。
     */
    /**
     * 构造「被拦截 → 去提工单」的跳转上下文（V1.3）。
     *
     * <p><b>为什么后端要主动给这几个字段</b>：客户端被拦后最自然的下一步是去建单，
     * 但如果只给一句报错文字，用户得自己回想「刚才是哪个库、哪张表、什么语句」，
     * 再去建单页手动选一遍库 —— 选错库是很容易发生的事。把上下文一并带过去，
     * 建单页就能直接预填，还能提示「这张表是 L3，审批要求按表级就高」。
     *
     * <p>字段全部可空：老后端 / 其它错误场景没有 data，客户端回退为「手动选库」。
     */
    private Map<String, Object> jumpContext(String reason, DsDatasource ds, String tableName, String secLevel) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("reason", reason);
        if (ds != null) {
            m.put("dsId", ds.getId());
            m.put("dsName", ds.getDsName());
            m.put("dbName", ds.getDbName());
        }
        if (tableName != null && !tableName.isBlank() && !"unknown".equals(tableName)) {
            m.put("tableName", tableName);
        }
        if (secLevel != null && !secLevel.isBlank()) {
            m.put("secLevel", secLevel);
        }
        return m;
    }

    private boolean isSystemObjectQuery(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            return false;
        }
        String s = rawSql.toLowerCase(Locale.ROOT);
        return s.contains("sys.")
                || s.contains("information_schema")
                || s.contains("performance_schema")
                || s.contains("sysobjects")
                || s.contains("syscolumns")
                || s.contains("sysindexes");
    }

    /**
     * 判断 SQL 是否自带行数限制（LIMIT / TOP / FETCH FIRST）。
     *
     * <p>为什么必须排除：{@code SELECT TOP 1 * FROM 大表} 与 {@code SELECT * FROM 大表}
     * 的扫描代价完全不同 —— 前者取到 1 行就停。只看「有没有 WHERE」会把它们一视同仁，
     * 导致「看一条样本数据」这种最常见的操作被熔断拦住，用户只能被迫确认或改写 SQL。
     *
     * <p>匹配是「关键字出现即认为有约束」的近似策略：宁可少拦（放过一两条可能较重的查询），
     * 也不要把明确限制了行数的查询误拦 —— 误拦的代价是用户每次都要点确认，最终会养成
     * 无脑点「确认执行」的习惯，熔断就彻底失效了。
     */
    private boolean hasRowLimit(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            return false;
        }
        String s = rawSql.toLowerCase(Locale.ROOT);
        return s.matches("(?s).*\\blimit\\s+\\d+.*")
                || s.matches("(?s).*\\btop\\s+\\d+.*")
                || s.matches("(?s).*\\btop\\s*\\(\\s*\\d+\\s*\\).*")
                || s.matches("(?s).*\\bfetch\\s+(first|next)\\s+\\d+.*")
                || s.matches("(?s).*\\brownum\\s*<=?\\s*\\d+.*");
    }

    // ==================================================================
    // §2.4 查询历史
    // ==================================================================
    /**
     * 当前用户的查询历史（含客户端补报）。
     *
     * <p>按 {@code event_time} 倒序（不是入库时间）—— 断网补报的记录入库晚但发生早，
     * 用入库时间排序会让历史顺序错乱。
     */
    public PageResult<QueryHistoryItem> history(LoginUser user, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 100);
        int offset = (p - 1) * s;

        List<AuditQueryLog> logs = queryLogMapper.listByConditions(
                user.userId(), null, null, null, null, null, null, offset, s);
        long total = queryLogMapper.countByConditions(
                user.userId(), null, null, null, null, null, null);

        List<QueryHistoryItem> records = new ArrayList<>();
        // 历史来自 audit_query_log（只有 ds_name 快照），分级按 ds_id 实时关联
        Map<Long, String> tiers = new HashMap<>();
        List<Long> dsIds = logs.stream()
                .map(AuditQueryLog::getDsId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (!dsIds.isEmpty()) {
            List<DsDatasource> dss = dsMapper.selectByIds(dsIds);
            if (dss != null) {
                for (DsDatasource ds : dss) {
                    tiers.put(ds.getId(), ds.getTier() == null ? null : ds.getTier().name());
                }
            }
        }
        for (AuditQueryLog l : logs) {
            String text = l.getSqlText() == null ? "" : l.getSqlText();
            if (text.length() > HISTORY_SQL_PREVIEW) {
                text = text.substring(0, HISTORY_SQL_PREVIEW) + "…";
            }
            records.add(new QueryHistoryItem(
                    fmt(l.getEventTime()),
                    l.getDsName(),
                    tiers.get(l.getDsId()),
                    text,
                    l.getDurationMs(),
                    l.getRowCount(),
                    Boolean.TRUE.equals(l.getIsSlow()),
                    Boolean.TRUE.equals(l.getIsTimeout())));
        }
        return PageResult.of(records, total, p, s);
    }

    // ==================================================================
    // §2.5 查询审计上报
    // ==================================================================

    /**
     * 客户端补报查询记录。
     *
     * <p><b>拒收未授权数据源</b>：不校验的话客户端可以随便上报任意 {@code dsId}，
     * 造成「某人查了他无权访问的库」的假审计，比没有审计更糟。
     *
     * <p>身份字段（{@code userName / deptName / dsName / ip}）一律由服务端补全。
     */
    public void reportQuery(LoginUser user, AuditQueryLogReport req, String ip) {
        DsDatasource ds = dsMapper.selectById(req.dsId());
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED, "数据源不存在或已删除，拒绝接收上报");
        }
        requireQueryGrant(user.userId(), req.dsId(), null);

        AuditQueryLog entry = new AuditQueryLog();
        LocalDateTime eventTime = parseDateTime(req.eventTime(), "eventTime");
        entry.setEventTime(eventTime);
        entry.setExpireAt(AuditRetention.queryLogExpireAt(eventTime));
        entry.setUserId(user.userId());
        entry.setUserName(user.name());
        entry.setDeptName(user.deptName());
        entry.setDsId(ds.getId());
        entry.setDsName(ds.getDsName());
        entry.setDbType(ds.getDbType());
        entry.setTableName(req.tableName());
        entry.setSqlText(req.sqlText());
        entry.setDurationMs(req.durationMs());
        entry.setRowCount(req.rowCount());
        entry.setScanRows(req.scanRows());
        entry.setIsSlow(Boolean.TRUE.equals(req.isSlow()));
        entry.setIsTimeout(Boolean.TRUE.equals(req.isTimeout()));
        entry.setErrorMsg(req.errorMsg());
        entry.setSource(AuditSource.CLIENT);
        entry.setClientVersion(req.clientVersion() == null ? user.clientVersion() : req.clientVersion());
        entry.setIp(ip);
        queryLogMapper.insert(entry);
    }

    // ==================================================================
    // §3.1 导出前检查
    // ==================================================================

    /**
     * 导出前检查（三态决策）。
     *
     * <p>顺序有意义：先判「能不能导」（DENY），再判「要不要审批」（NEED_APPROVAL），
     * 最后才是 ALLOW。反过来会让「无权限但行数少」的人拿到 ALLOW。
     */
    public ExportCheckResult checkExport(LoginUser user, ExportCheckRequest req) {
        DsDatasource ds = dsMapper.selectById(req.dsId());
        int threshold = ds == null || ds.getExportRowThreshold() == null
                ? 10_000 : ds.getExportRowThreshold();

        // DENY 判定 ①：数据源不存在 / 已停用
        if (ds == null || ds.getDeletedAt() != null) {
            return new ExportCheckResult("DENY", threshold, "数据源不存在或已删除");
        }
        if (ds.getStatus() != DsStatus.ENABLED) {
            return new ExportCheckResult("DENY", threshold, "数据源已停用，暂不可导出");
        }

        // DENY 判定 ②：没有该表的查询授权（能查才能导）
        try {
            requireQueryGrant(user.userId(), req.dsId(), req.tableName());
        } catch (BizException e) {
            return new ExportCheckResult("DENY", threshold,
                    "你对表 " + req.tableName() + " 没有查询授权，无法导出");
        }

        // DENY 判定 ③：导出权限点由 @RequiresPerm 在外层已校验，这里兜底防御
        if (!user.hasPerm(cn.infocenter.security.ClientPerms.EXPORT)) {
            return new ExportCheckResult("DENY", threshold, "当前角色没有导出权限");
        }

        /*
         * DENY 判定 ④：敏感表跨中心拦截（V12）。
         *
         * 与 /query/run 同口径 —— 否则「查询被拦、导出放行」就成了一条绕过查询拦截的路子。
         * 导出是数据外流风险最高的动作，跨中心成员对 L2+ 表只能先提导出审批工单。
         */
        cn.infocenter.domain.entity.SecTableLevel secRow =
                secRowFor(req.dsId(), ds.getDbName(), req.tableName());
        if (secRow != null && secRow.getSecurityLevel() != null
                && !cn.infocenter.ticket.assess.SecLevelRule.isInternalUser(secRow, user.centerName())
                && secRow.getSecurityLevel().rank() >= cn.infocenter.domain.enums.SecurityLevel.L2.rank()) {
            return new ExportCheckResult("DENY", threshold,
                    "表 " + req.tableName() + " 为" + secRow.getSecurityLevel().getDesc()
                            + "数据（" + secRow.getSecurityLevel() + "），跨部门导出需提交审批工单");
        }

        // NEED_APPROVAL：超过该库阈值
        int rows = req.rowCount() == null ? 0 : req.rowCount();
        if (rows > threshold) {
            return new ExportCheckResult("NEED_APPROVAL", threshold, null);
        }
        return new ExportCheckResult("ALLOW", threshold, null);
    }

    // ==================================================================
    // §3.2 记录导出事件
    // ==================================================================

    /**
     * 记录导出事件（成功与被拒都要调）。
     *
     * <p>三条校验，防止「事后补一张成功记录」把违规导出洗白：
     * <ol>
     *   <li>{@code isApproved=true} 时必须有真实存在、已通过、且属于本人的 EXPORT 工单；</li>
     *   <li>超阈值 + 未审批 → 直接拒（不允许留「成功」记录）；</li>
     *   <li>{@code isApproved=false} 时必须给出 {@code denyReason}（否则无法区分「被系统拒」与「客户端造假」）。</li>
     * </ol>
     */
    public void reportExport(LoginUser user, AuditExportLogReport req, String ip) {
        DsDatasource ds = dsMapper.selectById(req.dsId());
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED, "数据源不存在或已删除，拒绝接收上报");
        }
        requireQueryGrant(user.userId(), req.dsId(), null);

        int threshold = ds.getExportRowThreshold() == null ? 10_000 : ds.getExportRowThreshold();
        boolean approved = Boolean.TRUE.equals(req.isApproved());
        int rows = req.rowCount() == null ? 0 : req.rowCount();

        if (approved) {
            // 校验审批工单真实有效
            String no = req.approveTicketNo();
            if (no == null || no.isBlank()) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "声明已审批但未提供导出审批工单号");
            }
            Ticket t = ticketMapper.selectByNo(no.trim());
            if (t == null) {
                throw new BizException(ErrorCode.RULE_VIOLATION, "导出审批工单不存在：" + no);
            }
            if (t.getBizType() != TicketBizType.EXPORT) {
                throw new BizException(ErrorCode.RULE_VIOLATION, "工单 " + no + " 不是导出审批工单");
            }
            if (t.getStatus() != TicketStatus.APPROVED && t.getStatus() != TicketStatus.SUCCESS) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "导出审批工单 " + no + " 当前状态为「"
                                + (t.getStatus() == null ? "未知" : t.getStatus().getDesc())
                                + "」，未通过审批不能声明已审批");
            }
            if (!user.userId().equals(t.getCreatedBy())) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "导出审批工单 " + no + " 不是本人提交的，不能用于本次导出");
            }
            if (t.getRevokedAt() != null) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "导出审批工单 " + no + " 的放行资格已被撤销，不能用于本次导出");
            }
        } else {
            /*
             * isApproved=false 有三种子情形，必须分开判定 —— 混在一起会导致「正常导出上报不了」：
             *
             *   a) 行数未超阈值、无 denyReason  → 合法：本来就不需要审批，直接导出成功
             *   b) 有 denyReason                → 合法：导出被拒，留痕（被拒是事实，与行数无关）
             *   c) 行数超阈值、无 denyReason    → 42102：想用「未审批」记录洗白超阈值导出
             *
             * 早期版本把 a) 也当成非法（要求必须有 denyReason），会让「500 行直接导出」
             * 永远无法写入审计 —— 比漏审计更糟：用户会以为导出没被记录。
             */
            boolean denied = req.denyReason() != null && !req.denyReason().isBlank();
            if (!denied && rows > threshold) {
                throw new BizException(ErrorCode.RULE_VIOLATION,
                        "本次导出 " + rows + " 行，超过该库阈值 " + threshold
                                + "，必须经导出审批后才能上报成功记录");
            }
        }

        AuditExportLog entry = new AuditExportLog();
        entry.setEventTime(parseDateTime(req.eventTime(), "eventTime"));
        entry.setUserId(user.userId());
        entry.setUserName(user.name());
        entry.setDeptName(user.deptName());
        entry.setDsId(ds.getId());
        entry.setDsName(ds.getDsName());
        entry.setDbType(ds.getDbType());
        entry.setTableName(req.tableName());
        entry.setRowCount(rows);
        entry.setColumnsJson(toJson(req.columns()));
        entry.setFileSha256(req.fileSha256());
        entry.setFileSize(req.fileSize());
        entry.setExportChannel("CLIENT");
        entry.setIsApproved(approved);
        entry.setApproveTicketNo(approved ? req.approveTicketNo().trim() : null);
        entry.setDenyReason(approved ? null : req.denyReason());
        entry.setSource(AuditSource.CLIENT);
        entry.setIp(ip);
        entry.setClientVersion(user.clientVersion());
        exportLogMapper.insert(entry);
    }

    // ==================================================================
    // §3.3 提交导出审批工单
    // ==================================================================

    /** 委托 {@link TicketService#submitExport} —— 审批流程与变更工单完全复用，只是 payload 不同 */
    public Object submitExportTicket(LoginUser user, ExportTicketRequest req, String ip, String clientVersion) {
        return ticketService.submitExport(user, req.dsId(), req.tableName(), req.rowCount(),
                req.columns(), req.filter(), req.reason(), req.auditorUserIds(), ip, clientVersion);
    }

    // ==================================================================
    // 内部
    // ==================================================================

    private DsDatasource requireEnabledDs(Long dsId) {
        DsDatasource ds = dsMapper.selectById(dsId);
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在");
        }
        if (ds.getStatus() != DsStatus.ENABLED) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED, "数据源已停用，暂不可查询");
        }
        return ds;
    }

    /**
     * 按（库 + 表名）匹配表级安全分级行。
     *
     * <p>表名归一化与判定内核一致：去掉 schema 前缀（{@code dbo.xxx}）并转小写，
     * 否则客户端传 {@code dbo.Cght} 这类写法永远匹配不上清单。
     *
     * @return 命中的分级行；未配置 / 参数不完整返回 {@code null}
     */
    private cn.infocenter.domain.entity.SecTableLevel secRowFor(Long dsId, String dbName, String rawTable) {
        if (rawTable == null || rawTable.isBlank()) {
            return null;
        }
        String t = rawTable.trim();
        int dot = t.lastIndexOf('.');
        if (dot >= 0) {
            t = t.substring(dot + 1);
        }
        t = t.trim();
        if (t.isEmpty() || "unknown".equalsIgnoreCase(t)) {
            return null;
        }
        return secLevelRule.find(dsId, dbName, t.toLowerCase());
    }

    /**
     * 查询授权闸门：具体表行优先于 {@code *} 行。
     *
     * <p>与管理台授权联动语义一致：管理员给某人开了整库但单表收紧时，表级配置必须赢。
     */
    private void requireQueryGrant(Long userId, Long dsId, String tableName) {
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
            String which = tableName == null ? "该数据源" : "表 " + tableName;
            throw new BizException(ErrorCode.DATASOURCE_DENIED,
                    "你对" + which + "没有查询权限，请联系管理员授权");
        }
    }

    /** 写查询审计，返回 logId */
    private Long writeQueryLog(LoginUser user, DsDatasource ds, List<SqlParseItem> items,
                               QueryExecutor.Outcome outcome, String ip) {
        try {
            String table = items.isEmpty() ? null : items.get(0).targetTable;
            LocalDateTime eventTime = LocalDateTime.now();
            AuditQueryLog entry = new AuditQueryLog();
            entry.setEventTime(eventTime);
            // expire_at 是 NOT NULL 无默认列，漏赋值会直接 SQLIntegrityConstraintViolation
            entry.setExpireAt(AuditRetention.queryLogExpireAt(eventTime));
            entry.setUserId(user.userId());
            entry.setUserName(user.name());
            entry.setDeptName(user.deptName());
            entry.setDsId(ds.getId());
            entry.setDsName(ds.getDsName());
            entry.setDbType(ds.getDbType());
            entry.setTableName("unknown".equals(table) ? null : table);
            entry.setSqlText(joinSql(items));
            entry.setDurationMs(outcome.durationMs());
            entry.setRowCount(outcome.success() ? outcome.rows().size() : null);
            entry.setScanRows(null);
            entry.setIsSlow(outcome.success() && outcome.durationMs() > QueryExecutor.SLOW_THRESHOLD_MS);
            entry.setIsTimeout("TIMEOUT".equals(outcome.errorCode()));
            entry.setErrorMsg(outcome.success() ? null : outcome.errorMsg());
            entry.setSource(AuditSource.SERVER);
            entry.setClientVersion(user.clientVersion());
            entry.setIp(ip);
            queryLogMapper.insert(entry);
            return entry.getId();
        } catch (Exception e) {
            // 审计写失败不能把「查询本身成功」变成失败：记日志后返回 null
            log.error("查询审计写入失败（查询结果仍返回）", e);
            return null;
        }
    }

    private String joinSql(List<SqlParseItem> items) {
        StringBuilder sb = new StringBuilder();
        for (SqlParseItem it : items) {
            if (sb.length() > 0) {
                sb.append(";\n");
            }
            sb.append(it.sqlText);
        }
        return sb.toString();
    }

    private int clamp(Integer value, int min, int max, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        return Math.min(Math.max(value, min), max);
    }

    /**
     * 取异常描述的首行（去掉换行与堆栈），用于拼接给用户看的错误提示。
     *
     * <p>jsqlparser 的 ParseException 原文是多行带 "at line 1, column 12" 的英文，
     * 整段贴进 toast 只会变成一坨噪音，这里只保留第一行的关键片段。
     */
    private static String firstLine(Object reason) {
        if (reason == null) {
            return "";
        }
        String s = String.valueOf(reason).replace("\r", "\n");
        int nl = s.indexOf('\n');
        if (nl >= 0) {
            s = s.substring(0, nl);
        }
        s = s.trim();
        if (s.isEmpty()) {
            return "";
        }
        if (s.length() > 80) {
            s = s.substring(0, 80) + "…";
        }
        return "；解析器：" + s;
    }

    private LocalDateTime parseDateTime(String text, String field) {
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAM, field + " 不能为空");
        }
        try {
            return LocalDateTime.parse(text.trim(), DATE_TIME);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    field + " 格式须为 yyyy-MM-dd HH:mm:ss，收到：" + text);
        }
    }

    private String fmt(LocalDateTime t) {
        return t == null ? null : t.format(DATE_TIME);
    }

    private String newToken() {
        byte[] b = new byte[24];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder(48);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    private String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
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
}
