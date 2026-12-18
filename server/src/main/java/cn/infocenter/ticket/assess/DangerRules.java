package cn.infocenter.ticket.assess;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 内置危险规则 R1~R8（规则字典见需求文档 §5.4.2 与 db_design 03 域 §2）。
 *
 * <p>动作分两档：
 * <ul>
 *   <li><b>ESCALATE</b>：把该条语句等级抬到 {@code HIGH_RISK}（继续走审批，不拦截）；</li>
 *   <li><b>BLOCK</b>：仅 R7（存储过程 / 动态 SQL）——assess 与 submit 直接 42203 拒绝。</li>
 * </ul>
 *
 * <p>解析失败的语句不触发任何规则（fail-safe：直接判 HIGH_RISK 继续走，
 * 契约明示只有 R7 才 BLOCK——避免「解析器不认识」误伤正常方言）。
 *
 * <p>影响行数预估（R3）本期恒不触发：EXPLAIN 依赖目标库连通性，
 * 判定阶段不连库；{@code judgeDetail} 中标记 {@code estimate=deferred}。
 */
public final class DangerRules {

    private DangerRules() {
    }

    /** 单工单语句数量上限（R4） */
    public static final int STMT_COUNT_LIMIT = 10;

    /** 影响行数阈值（R3，本期不触发） */
    public static final long AFFECTED_ROWS_THRESHOLD = 10_000;

    /** BLOCK 类规则码（命中即 42203） */
    public static final Set<String> BLOCK_CODES = Set.of("R7");

    /** 恒真谓词特征（轻量、方言无关；命中同时视为「无有效 WHERE」，触发 R1） */
    private static final Pattern TAUTOLOGY_EQ_NUMBERS = Pattern.compile("(?i)(\\b\\d+\\s*=\\s*\\d+\\b)");
    private static final Pattern TAUTOLOGY_EQ_STRINGS =
            Pattern.compile("(?i)'([^']*)'\\s*=\\s*'\\1'");
    private static final Pattern TAUTOLOGY_ONE_EQ_ONE = Pattern.compile("(?i)\\b1\\s*=\\s*1\\b");

    /**
     * 逐条评估规则（在 {@link SqlAssessor} 解析出单条语句特征后调用）。
     *
     * @param item     单条解析产物（可变：方法会填充 dangerRuleCodes 并按规则抬等级）
     * @param stmtCount 整单语句数（R4 用）
     */
    static void evaluate(SqlParseItem item, int stmtCount) {
        Set<String> codes = new LinkedHashSet<>();
        boolean escalate = false;

        // R7 BLOCK：存储过程 / 动态 SQL —— 最高优先级
        if (item.statementType == cn.infocenter.domain.enums.StatementType.OTHER
                && item.callLike) {
            codes.add("R7");
        }

        // R1：UPDATE/DELETE 无 WHERE 或恒真
        if ((item.statementType == cn.infocenter.domain.enums.StatementType.UPDATE
                || item.statementType == cn.infocenter.domain.enums.StatementType.DELETE)
                && (!item.hasWhere || item.isTautology)) {
            codes.add("R1");
            escalate = true;
        }

        // R6：DELETE 无条件（与 R1 重叠但语义独立 —— 审计报表按 R6 单独统计「整表删除」）
        if (item.statementType == cn.infocenter.domain.enums.StatementType.DELETE && !item.hasWhere) {
            codes.add("R6");
            escalate = true;
        }

        // R2：DROP / TRUNCATE
        if (item.dropOrTruncate) {
            codes.add("R2");
            escalate = true;
        }

        // R5：破坏性 DDL（删列 / 改类型）——解析层已标记
        if (item.destructiveDdl) {
            codes.add("R5");
            escalate = true;
        }

        // R8：多表写（UPDATE/DELETE 带 JOIN）或 INSERT...SELECT
        if (item.multiTableWrite) {
            codes.add("R8");
            escalate = true;
        }

        // R1 复用（口径见 db_design 03 域 §3.1）：upsert（ON DUPLICATE KEY UPDATE /
        // ON CONFLICT DO UPDATE / REPLACE）的更新分支没有 WHERE，
        // 与「无 WHERE 的 UPDATE」同性质 —— 复用 R1 抬高危
        if (item.statementType == cn.infocenter.domain.enums.StatementType.INSERT && item.upsertBranch) {
            codes.add("R1");
            escalate = true;
        }

        // R4：整单语句数超限（Service 层已硬拒 42201，这里仅标记供展示）
        if (stmtCount > STMT_COUNT_LIMIT) {
            codes.add("R4");
        }

        item.dangerRuleCodes.addAll(codes);
        if (escalate) {
            item.stmtClass = cn.infocenter.domain.enums.StmtClass.HIGH_RISK;
        }
    }

    /** 恒真谓词判定（供解析层调用） */
    public static boolean isTautology(String whereText) {
        if (whereText == null || whereText.isBlank()) {
            return false;
        }
        return TAUTOLOGY_ONE_EQ_ONE.matcher(whereText).find()
                || TAUTOLOGY_EQ_NUMBERS.matcher(whereText).matches()
                || TAUTOLOGY_EQ_STRINGS.matcher(whereText).find();
    }

}
