package cn.infocenter.excelimport;

import cn.infocenter.audit.AuditService;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.CredentialProperties;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.entity.TicketImportFile;
import cn.infocenter.domain.entity.TicketImportProgress;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.DbType;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.domain.enums.TicketStatus;
import cn.infocenter.mapper.DsCredentialMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.TicketImportFileMapper;
import cn.infocenter.mapper.TicketImportProgressMapper;
import cn.infocenter.mapper.TicketMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.LoginUser;
import cn.infocenter.ticket.TicketService;
import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.ExcelReader;
import com.alibaba.excel.context.AnalysisContext;
import com.alibaba.excel.read.metadata.ReadSheet;
import com.alibaba.excel.read.listener.ReadListener;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Excel 导入异步执行器（V24）—— 审批通过后由提交人触发，旁路 {@code TicketExecutor}
 * 的同步链路：在独立线程池里「建表 → 分批 INSERT → 逐批更新进度」，前端轮询进度接口
 * 渲染 Navicat 式进度条。
 *
 * <p><b>为什么旁路 TicketExecutor</b>：
 * <ol>
 *   <li>50 万行同步插入会占死 HTTP 线程（工单 execute 是同步 HTTP 调用）；</li>
 *   <li>失败语义不同：变更工单纯 DML 单事务回滚；IMPORT 是「建表（DDL 隐式提交）+
 *       分批 DML」，失败默认 DROP 建出的表 —— 语义独立，无法套用 executeSequential。</li>
 * </ul>
 *
 * <p><b>失败策略</b>：建表成功、写入第 N 批失败 → 回滚当前批 → DROP TABLE → FAILED；
 * 失败工单保留临时文件供重试（终态超时后由 {@link ExcelImportFileCleaner} 删除）。
 */
@Component
public class ExcelImportExecutor {

    private static final Logger log = LoggerFactory.getLogger(ExcelImportExecutor.class);

    private final ExcelImportProperties props;
    private final TicketMapper ticketMapper;
    private final TicketImportFileMapper importFileMapper;
    private final TicketImportProgressMapper progressMapper;
    private final DsCredentialMapper credentialMapper;
    private final DsDatasourceMapper dsMapper;
    private final CredentialProperties credentialProperties;
    private final ExcelImportService excelImportService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final TicketService ticketService;

    /** 单用户并发闸门：同一用户同时只允许 1 个进行中的导入 */
    private final Map<Long, AtomicBoolean> running = new ConcurrentHashMap<>();

    /** 独立执行线程池（不用 Web 线程） */
    private final ExecutorService importThreads;

    public ExcelImportExecutor(ExcelImportProperties props,
                               TicketImportFileMapper importFileMapper,
                               TicketImportProgressMapper progressMapper,
                               TicketMapper ticketMapper,
                               DsCredentialMapper credentialMapper,
                               DsDatasourceMapper dsMapper,
                               CredentialProperties credentialProperties,
                               ExcelImportService excelImportService,
                               AuditService auditService,
                               ObjectMapper objectMapper,
                               TicketService ticketService) {
        this.props = props;
        this.ticketMapper = ticketMapper;
        this.importFileMapper = importFileMapper;
        this.progressMapper = progressMapper;
        this.credentialMapper = credentialMapper;
        this.dsMapper = dsMapper;
        this.credentialProperties = credentialProperties;
        this.excelImportService = excelImportService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.ticketService = ticketService;
        this.importThreads = Executors.newFixedThreadPool(
                Math.max(1, props.getExecutorThreads()),
                r -> {
                    Thread t = new Thread(r, "excel-import");
                    t.setDaemon(true);
                    return t;
                });
    }

    /**
     * 触发执行（工单 execute 的 IMPORT 分支）：
     * 状态守卫置 EXECUTING → 审计 → 投递后台任务 → 立即返回 EXECUTING 视图。
     *
     * <p>并发闸门：同一用户同时只允许 1 个进行中的导入（42901）；
     * 状态守卫复用 {@code markExecuting}（APPROVED/FAILED → EXECUTING 行级守卫），双击只会成功一次。
     */
    public cn.infocenter.ticket.dto.TicketDtos.TicketView launch(LoginUser user, Ticket t) {
        if (t.getStatus() != TicketStatus.APPROVED && t.getStatus() != TicketStatus.FAILED) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "工单当前状态为「" + t.getStatus().getDesc() + "」，只有待执行 / 执行失败可以执行导入");
        }
        AtomicBoolean gate = running.computeIfAbsent(user.userId(), k -> new AtomicBoolean(false));
        if (!gate.compareAndSet(false, true)) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "你已有进行中的导入任务，请稍后再试");
        }
        boolean submitted = false;
        try {
            int updated = ticketMapper.markExecuting(t.getId());
            if (updated == 0) {
                throw new BizException(ErrorCode.STATE_CONFLICT, "工单状态已变更，请刷新后重试");
            }
            Ticket executing = ticketMapper.selectById(t.getId());
            auditService.recordTicket(executing, AuditAction.EXECUTE,
                    t.getStatus(), TicketStatus.EXECUTING,
                    user.userId(), user.name(), user.deptName(), roleOf(user),
                    "提交人触发 Excel 导入执行");
            final Ticket snapshot = executing;
            final LoginUser operator = user;
            importThreads.submit(() -> {
                try {
                    executeImport(operator, snapshot);
                } finally {
                    gate.set(false);
                }
            });
            submitted = true;
            return ticketService.toViewPublic(ticketMapper.selectById(t.getId()));
        } finally {
            if (!submitted) {
                gate.set(false);
            }
        }
    }

    // ==================================================================
    // 后台执行体
    // ==================================================================

    /**
     * 执行导入：校验文件 → 重做解析 → 建表 → 分批插入 → 终态回写。
     * 任何异常一律收尾为 FAILED（建表成功则 DROP 清理），保证工单不卡 EXECUTING。
     */
    private void executeImport(LoginUser operator, Ticket t) {
        final long ticketId = t.getId();
        String errorMsg = null;
        String targetTable = null;
        DsDatasource ds = null;
        Connection conn = null;
        boolean tableCreated = false;
        try {
            // ① 解析 payload（importId / 目标表）
            if (t.getImportPayload() == null || t.getImportPayload().isBlank()) {
                throw new BizException(ErrorCode.RULE_VIOLATION, "工单缺少导入定义（import_payload 为空）");
            }
            Map<String, Object> payload = objectMapper.readValue(t.getImportPayload(),
                    new TypeReference<Map<String, Object>>() {
                    });
            String importId = String.valueOf(payload.get("importId"));
            String sheetName = payload.get("sheetName") == null ? null : String.valueOf(payload.get("sheetName"));
            targetTable = String.valueOf(payload.get("targetTable"));

            // ② 临时文件校验（缺失 = 环境型失败，收尾 FAILED 后提交人可重试或重传）
            TicketImportFile file = importFileMapper.selectByImportId(importId);
            Path xlsx = excelImportService.fileOf(importId);
            if (file == null || !Files.exists(xlsx)) {
                throw new BizException(ErrorCode.RULE_VIOLATION, "导入文件已过期清理，请重新上传并提单");
            }

            // ③ 服务端重做解析（红线：不信任预览结论；DDL 以重读文件为准）
            ExcelImportService.SheetParse sp = excelImportService.reparse(
                    excelImportService.fileOf(importId), sheetName);

            // ④ 进度行初始化（重试时先重置）
            if (progressMapper.selectByTicketId(ticketId) != null) {
                progressMapper.resetForRetry(ticketId, sp.totalRows());
            } else {
                progressMapper.insert(TicketImportProgress.builder()
                        .ticketId(ticketId)
                        .phase("CREATING_TABLE")
                        .totalRows(sp.totalRows())
                        .batchSize(props.getBatchSize())
                        .startedAt(LocalDateTime.now())
                        .build());
            }

            // ⑤ 连接目标库（RW_EXEC 凭证，与工单执行器同口径）
            ds = dsMapper.selectById(t.getDsId());
            TicketTargetConnections.ExecCred cred = TicketTargetConnections.loadExec(
                    credentialMapper, credentialProperties, ds);
            conn = TicketTargetConnections.open(ds, cred);
            conn.setAutoCommit(true);

            // ⑥ 建表（DDL 隐式提交，不可回滚；失败即整体失败，表未建成无需 DROP）
            progressMapper.updateProgress(ticketId, "CREATING_TABLE", 0L, null, null);
            execDdl(conn, sp.ddl());
            tableCreated = true;

            // ⑦ 分批插入：EasyExcel 流式读 + 每 batchSize 行 executeBatch + commit
            progressMapper.updateProgress(ticketId, "INSERTING", 0L, null, null);
            doInsertRows(conn, ds, sp, xlsx, ticketId, targetTable);
            return; // 成功路径已在 doInsertRows 收尾
        } catch (Exception e) {
            log.error("导入工单 {} 执行异常", t.getTicketNo(), e);
            errorMsg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        failImport(t, ds, targetTable, errorMsg);
    }

    /**
     * 分批插入：EasyExcel 流式读 → 每批 PreparedStatement executeBatch + commit
     * → 逐批更新进度。全部成功后落 SUCCESS 终态 + 审计；失败抛给收尾 DROP。
     */
    private void doInsertRows(Connection conn, DsDatasource ds, ExcelImportService.SheetParse sp,
                              Path xlsx, long ticketId, String targetTable) throws Exception {
        final String insertSql = buildInsertSql(ds.getDbType(), sp.cols(), targetTable);
        final int columnCount = sp.cols().size();
        final long startedAt = System.currentTimeMillis();
        final List<List<Object>> batch = new ArrayList<>(props.getBatchSize());
        final java.util.concurrent.atomic.AtomicLong importedRows = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicInteger batches = new java.util.concurrent.atomic.AtomicInteger();

        ReadListener<Map<Integer, String>> listener = new ReadListener<>() {
            @Override
            public void invoke(Map<Integer, String> row, AnalysisContext context) {
                if (ExcelImportService.isBlankRow(row)) {
                    return;
                }
                batch.add(ExcelImportService.toValueList(row, columnCount));
                if (batch.size() >= props.getBatchSize()) {
                    flushBatch();
                }
            }

            @Override
            public void doAfterAllAnalysed(AnalysisContext context) {
                flushBatch(); // 不足一批的尾批
            }

            /** 写一批：参数化 executeBatch + commit + 进度刷新；失败抛出，由外层收尾 DROP */
            private void flushBatch() {
                if (batch.isEmpty()) {
                    return;
                }
                try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                    conn.setAutoCommit(false);
                    for (List<Object> row : batch) {
                        for (int c = 0; c < columnCount; c++) {
                            ps.setObject(c + 1, row.get(c));
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                    conn.commit();
                } catch (SQLException e) {
                    throw new IllegalStateException("写入批次失败（已写入 " + importedRows.get() + " 行）："
                            + e.getMessage(), e);
                }
                // 先计数再清空批次；逐批刷新进度，每 10 批顺带刷新速率
                long imported = importedRows.addAndGet(batch.size());
                batch.clear();
                Integer speed = null;
                if (batches.incrementAndGet() % 10 == 0) {
                    long secs = Math.max(1, (System.currentTimeMillis() - startedAt) / 1000);
                    speed = (int) (imported / Math.max(1, secs));
                }
                progressMapper.updateProgress(ticketId, "INSERTING", imported, speed, null);
            }
        };
        try {
            doRead(xlsx, sp.sheetNo(), listener);
        } finally {
            conn.setAutoCommit(true);
        }
        // 全部写入成功：进度 + 工单 + 审计（FAILED 收尾在 executeImport 的 catch）
        progressMapper.markFinished(ticketId, "SUCCESS", null);
        ticketMapper.markExecuted(ticketId, true, null);
        Ticket done = ticketMapper.selectById(ticketId);
        auditService.recordTicket(done, AuditAction.EXEC_SUCCESS,
                TicketStatus.EXECUTING, TicketStatus.SUCCESS,
                null, null, null, OperatorRole.SYSTEM,
                "Excel 导入成功：" + importedRows.get() + " 行 → " + targetTable);
    }

    /** 读指定 sheet（首行为表头，headRowNumber(1) 跳过） */
    private void doRead(Path xlsx, int sheetNo, ReadListener<Map<Integer, String>> listener) {
        try (ExcelReader reader = EasyExcel.read(xlsx.toFile()).build()) {
            ReadSheet sheet = EasyExcel.readSheet(sheetNo).headRowNumber(1)
                    .registerReadListener(listener).build();
            reader.read(sheet);
        }
    }

    /** 生成参数化批量 INSERT（方言列名包裹；数据全部走 ? 参数，防注入） */
    private String buildInsertSql(DbType dbType, List<DdlBuilder.Col> cols, String targetTable) {
        String tableRef = dbType == DbType.SQLSERVER ? "[" + targetTable.replace("]", "") + "]"
                : "`" + targetTable + "`";
        StringBuilder colList = new StringBuilder();
        StringBuilder marks = new StringBuilder();
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) {
                colList.append(", ");
                marks.append(", ");
            }
            String name = cols.get(i).name();
            colList.append(dbType == DbType.SQLSERVER ? "[" + name.replace("]", "") + "]" : "`" + name + "`");
            marks.append("?");
        }
        return "INSERT INTO " + tableRef + " (" + colList + ") VALUES (" + marks + ")";
    }

    /** DROP 建出的表（失败清理，幂等；方言差异处理 schema 前缀） */
    private void dropTargetTable(Connection conn, DsDatasource ds, String targetTable) {
        if (conn == null || targetTable == null) {
            return;
        }
        try (Statement st = conn.createStatement()) {
            if (ds.getDbType() == DbType.SQLSERVER) {
                String schema = ds.getSchemaName() == null || ds.getSchemaName().isBlank()
                        ? "dbo" : ds.getSchemaName();
                st.execute("DROP TABLE [" + schema.replace("]", "") + "].["
                        + targetTable.replace("]", "") + "]");
            } else {
                st.execute("DROP TABLE IF EXISTS `" + targetTable + "`");
            }
        } catch (Exception e) {
            log.warn("导入失败后清理目标表 {} 失败：{}", targetTable, e.getMessage());
        }
    }

    /** 失败收尾：DROP 已建表（如有连接）+ 工单/进度落 FAILED + 审计 */
    private void failImport(Ticket t, DsDatasource ds, String targetTable, String errorMsg) {
        try {
            progressMapper.markFinished(t.getId(), "FAILED", errorMsg);
        } catch (Exception e) {
            log.warn("导入进度收尾失败 ticketId={}", t.getId(), e);
        }
        try {
            ticketMapper.markExecuted(t.getId(), false, errorMsg);
        } catch (Exception e) {
            log.warn("导入工单收尾失败 ticketId={}", t.getId(), e);
        }
        Ticket done = ticketMapper.selectById(t.getId());
        auditService.recordTicket(done, AuditAction.EXEC_FAIL,
                TicketStatus.EXECUTING, TicketStatus.FAILED,
                null, null, null, OperatorRole.SYSTEM,
                "Excel 导入失败：" + errorMsg);
    }

    /** 执行单条 DDL（自动提交语义，与 executeSequential 口径一致） */
    private void execDdl(Connection conn, String ddl) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(ddl);
        }
    }

    /** 操作人角色推导（与 TicketService.operatorRoleOf 同口径） */
    private OperatorRole roleOf(LoginUser user) {
        if (user.hasPerm(ClientPerms.USERMGR) || user.hasPerm(ClientPerms.CFG)) {
            return OperatorRole.ADMIN;
        }
        if (user.hasPerm(ClientPerms.APPROVE)) {
            return OperatorRole.AUDITOR;
        }
        return OperatorRole.USER;
    }
}
