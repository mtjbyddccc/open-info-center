package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.ExecStatus;
import cn.infocenter.domain.enums.StmtClass;
import cn.infocenter.domain.enums.StatementType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 工单语句（{@code ticket_sql}）—— 一张表同时承担三件事。
 *
 * <p><b>用途</b>：① 工单内的 SQL 明细；② 「语句放行名单」（D14）的匹配依据；
 * ③ 语句级执行结果（原 {@code ticket_sql_result} 已合入）。
 *
 * <p><b>关键约束</b>：
 * <ul>
 *   <li><b>{@code stmtTemplate} / {@code stmtHash}</b>：模板是字面量归一化后的语句（{@code 'PAID'} / 123 → {@code ?}），
 *       {@code stmtHash} = SHA-256(模板)，是放行名单的等值匹配键；表名与列名<b>不归一化</b>，
 *       以便与授权表的 {@code table_name} 对齐。</li>
 *   <li><b>{@code targetTable}</b>：写目标表；{@code SELECT} 取主表，必须与 {@code sys_user_ds_grant.table_name} 对得上，
 *       否则授权闸门会误判。</li>
 *   <li><b>{@code judgeDetail}</b>：判定明细（恒真原因 / 谓词归一化 / 计划摘要），是审批与申诉的凭据。</li>
 *   <li><b>{@code execStatus}</b>：语句级执行结果；含 DDL 的工单逐条执行，失败即停，其余标 {@code SKIPPED}。</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketSql {

    /** 主键 */
    private Long id;

    /** → ticket.id */
    private Long ticketId;

    /** 工单内序号 */
    private Integer seqNo;

    /** SQL 全文 */
    private String sqlText;

    /** 归一化语句模板（字面量→?），放行名单的匹配依据 */
    private String stmtTemplate;

    /** SHA-256(stmt_template)，等值匹配用 */
    private String stmtHash;

    /** SELECT/INSERT/UPDATE/DELETE/DDL/OTHER */
    private StatementType statementType;

    /** 判定快照 READ_ONLY/NORMAL/HIGH_RISK */
    private StmtClass stmtClass;

    /** 写目标表；SELECT 取主表（与授权表对齐） */
    private String targetTable;

    /** 涉及的其它表（JOIN 等）（JSON 原文） */
    private String readTables;

    /** 提取出的 WHERE 原文 */
    private String whereClause;

    /** 被写列数组（JSON 原文） */
    private String setColumns;

    /** 谓词是否恒真 */
    private Boolean isTautology;

    /** 是否有 WHERE */
    private Boolean hasWhere;

    /** 预估影响行数（执行计划） */
    private Long estAffectedRows;

    /** 预估扫描行数 */
    private Long estScanRows;

    /** 命中的内置规则码 R1~R8（JSON 原文） */
    private String dangerRuleCodes;

    /** 判定明细：恒真原因/谓词归一化/计划摘要（JSON 原文） */
    private String judgeDetail;

    /** PENDING/SUCCESS/FAILED/SKIPPED */
    private ExecStatus execStatus;

    /** 实际影响行数 */
    private Long affectedRows;

    /** 错误码 */
    private String errorCode;

    /** 错误信息 */
    private String errorMsg;

    /** 执行完成时间 */
    private LocalDateTime executedAt;

    /** 执行耗时（毫秒） */
    private Integer durationMs;

    /** 创建时间 */
    private LocalDateTime createdAt;
}
