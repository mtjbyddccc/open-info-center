package cn.infocenter.ticket.dto;

import java.util.List;

/**
 * 工单域出参 DTO（契约见 `server/api/02-tickets.md`）。
 *
 * <p>这些是<b>响应视图</b>，请求体见 {@link TicketRequests}。
 *
 * <p><b>快照语义</b>：{@code dsName / submitter / approvers[].name} 都是提单时刻的快照，
 * 之后人员改名、数据源改名都不影响历史工单的展示 —— 审批凭据必须可长期追溯。
 */
public final class TicketDtos {

    private TicketDtos() {
    }

    // ==================================================================
    // §2 判定预检
    // ==================================================================

    /**
     * 单条语句判定项。
     *
     * @param seqNo          工单内序号（1 起）
     * @param sqlText        SQL 原文
     * @param statementType  SELECT / INSERT / UPDATE / DELETE / DDL / OTHER
     * @param stmtClass      READ_ONLY / NORMAL / HIGH_RISK
     * @param targetTable    写目标表；SELECT 取主表
     * @param readTables     涉及的其它表（JOIN）
     * @param hasWhere       是否有 WHERE
     * @param isTautology    谓词是否恒真
     * @param whereNotApplicable 该语句类型本就没有 WHERE 子句（INSERT）——「无 WHERE」不是危险
     * @param securityLevel  命中的表级安全分级（L1~L4；未命中敏感表为 null）
     * @param estAffectedRows 预估影响行数（本期恒 null，EXPLAIN 依赖目标库连通性）
     * @param dangerRuleCodes 命中的规则码 R1~R8
     * @param whitelistHit   本条模板是否已放行
     * @param judgeDetail    判定明细（给人看的依据）
     */
    public record StmtAssessItem(
            int seqNo,
            String sqlText,
            String statementType,
            String stmtClass,
            String targetTable,
            List<String> readTables,
            boolean hasWhere,
            boolean isTautology,
            boolean whereNotApplicable,
            String securityLevel,
            Long estAffectedRows,
            List<String> dangerRuleCodes,
            boolean whitelistHit,
            Object judgeDetail) {
    }

    /**
     * 整单判定结论。
     *
     * @param stmts          逐条判定
     * @param stmtCount      语句条数（R4 阈值 10）
     * @param stmtClass      整单等级（取最严）
     * @param minApprovers   审批人数下限（0=免审批 / 1=单人 / ≥2=会签）
     * @param requireOwner   是否必须含 1 名数据 Owner
     * @param estAffectedRows 预估影响行数（本期恒 null）
     * @param estScanRows    预估扫描行数（本期恒 null）
     * @param isFullTable    是否全表变更
     * @param dangerRuleCodes 整单命中的规则码（去重）
     * @param whitelistHit   整单是否命中放行名单（全部写语句都命中才为 true）
     * @param writeCount     变更语句条数（0 = 全部只读，提交会被拒）
     * @param securityLevel  整单命中的最高表级安全分级（L1~L4；未命中敏感表为 null）
     */
    public record Assessment(
            List<StmtAssessItem> stmts,
            int stmtCount,
            String stmtClass,
            int minApprovers,
            boolean requireOwner,
            Long estAffectedRows,
            Long estScanRows,
            boolean isFullTable,
            List<String> dangerRuleCodes,
            boolean whitelistHit,
            int writeCount,
            String securityLevel) {
    }

    // ==================================================================
    // §3.1 提单前选审核人
    // ==================================================================

    /**
     * 候选审核人。
     *
     * @param userId      sys_user.id
     * @param name        姓名
     * @param deptName    部门
     * @param auditorKind AUDITOR / OWNER
     */
    public record AuditorOption(
            Long userId,
            String name,
            String deptName,
            String auditorKind) {
    }

    /**
     * 候选审核人池 + 该库的审批要求。
     *
     * @param minApprovers     当前口径（NORMAL）的人数下限
     * @param requireOwner     是否必须含 Owner
     * @param whitelistEnabled 该库放行名单开关（false 时全部语句需审批）
     * @param auditors         候选池（已排除当前登录人）
     */
    public record AuditorPool(
            int minApprovers,
            boolean requireOwner,
            boolean whitelistEnabled,
            List<AuditorOption> auditors) {
    }

    // ==================================================================
    // §4 列表 / §5 详情
    // ==================================================================

    /** 列表项（分页） */
    public record TicketListItem(
            String ticketNo,
            String bizType,
            String title,
            String dsName,
            /** 数据源分级 L1/L2/L3（按 ds_id 实时关联；库已删时为 null） */
            String dsTier,
            String submitterName,
            String status,
            String stmtClass,
            int approverCount,
            int approvedCount,
            int rejectedCount,
            String myApprovalStatus,
            String createdAt) {
    }

    /** 人员快照 */
    public record UserSnapshot(
            Long userId,
            String name,
            String deptName) {
    }

    /** 审批人（会签进度） */
    public record ApproverItem(
            Long userId,
            String name,
            String deptName,
            String auditorKind,
            int seqNo,
            String status,
            String opinion,
            String rejectReasonCode,
            String actedAt) {
    }

    /** 语句明细 + 执行结果 */
    public record TicketSqlItem(
            int seqNo,
            String sqlText,
            String stmtTemplate,
            String statementType,
            String stmtClass,
            String targetTable,
            boolean hasWhere,
            boolean isTautology,
            /** INSERT 等本无 WHERE 子句的语句：true 时「无 WHERE」不构成危险提示 */
            boolean whereNotApplicable,
            /** 命中的表级安全分级（L1~L4；提交时快照，未命中敏感表为 null） */
            String securityLevel,
            Long estAffectedRows,
            Long estScanRows,
            List<String> dangerRuleCodes,
            String execStatus,
            Long affectedRows,
            String errorCode,
            String errorMsg,
            String executedAt,
            Integer durationMs) {
    }

    /** 工单详情 */
    public record TicketView(
            String ticketNo,
            String bizType,
            Long dsId,
            String dsName,
            /** 数据源分级 L1/L2/L3（按 ds_id 实时关联；库已删时为 null） */
            String dsTier,
            String dbType,
            String title,
            String reason,
            String status,
            UserSnapshot submitter,
            String stmtClass,
            int minApprovers,
            boolean requireOwner,
            Long estAffectedRows,
            Long estScanRows,
            boolean isFullTable,
            Object dangerSnapshot,
            Object exportPayload,
            /**
             * 申请内容快照（{@code ticket.ops_payload} 解析后），仅 OPS / CALIBER / CALC_PARAM 工单有值：
             * OPS = opTitle/opDesc/opSql/opTime…；
             * CALIBER = op(CREATE/UPDATE/DELETE) / metricName / before / after / target / deleteSnapshot；
             * CALC_PARAM = op / paramName / before / target / deleteSnapshot。
             *
             * <p>这三类工单没有 {@code ticket_sql} 行（{@code sqls} 为空），审核人必须靠快照看到
             * 「到底改了哪些口径字段」，因此在详情接口下发，供工单页面做字段级前后对比。
             */
            Object opsPayload,
            /** 草稿原文（仅 DRAFT 态有值）：{sql, multiStatement, delimiter}，编辑回显用 */
            Object draftPayload,
            /** Excel 导入定义（V24，仅 bizType=IMPORT 有值）：{importId,fileName,sheetName,targetTable,columns[],totalRows} */
            Object importPayload,
            String expectExecAt,
            String submittedAt,
            String approvedAt,
            String executedAt,
            int execBatchNo,
            String revokedAt,
            Long revokedBy,
            String errorMsg,
            List<ApproverItem> approvers,
            List<TicketSqlItem> sqls,
            String createdAt,
            String updatedAt) {
    }

    // ==================================================================
    // §9 流转时间线
    // ==================================================================

    /**
     * 时间线条目（数据源为 {@code audit_change_log}，category='TICKET'）。
     *
     * @param operatorName 系统动作时为 null
     * @param operatorRole USER / AUDITOR / ADMIN / SYSTEM
     */
    public record FlowItem(
            int seqNo,
            String eventTime,
            String action,
            String operatorName,
            String operatorRole,
            String fromValue,
            String toValue,
            String detail,
            Object extra) {
    }
}
