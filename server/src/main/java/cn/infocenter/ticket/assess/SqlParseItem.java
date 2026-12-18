package cn.infocenter.ticket.assess;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单条语句的解析产物（判定内核中间模型，可变 —— 解析与规则评估分两阶段填充）。
 *
 * <p>落库映射：{@code ticket_sql} 的判定快照列全部来自本对象；
 * {@link #judgeDetail} 是给人看的判定依据（JSON 落 {@code ticket_sql.judge_detail}）。
 */
public final class SqlParseItem {

    /** 工单内序号（1 起） */
    public int seqNo;

    /** 语句原文（不含分号） */
    public String sqlText;

    /** 语句类型 SELECT/INSERT/UPDATE/DELETE/DDL/OTHER */
    public cn.infocenter.domain.enums.StatementType statementType =
            cn.infocenter.domain.enums.StatementType.OTHER;

    /** 语句等级（解析失败 fail-safe HIGH_RISK；规则命中 ESCALATE 抬级） */
    public cn.infocenter.domain.enums.StmtClass stmtClass =
            cn.infocenter.domain.enums.StmtClass.NORMAL;

    /** 写目标表（SELECT 取主表），小写纯表名 */
    public String targetTable;

    /** 涉及的其它表（JOIN / IN 子查询外层可见表），小写 */
    public List<String> readTables = new ArrayList<>();

    /** WHERE 原文（提取用于展示与恒真判定，可为 null） */
    public String whereClause;

    public boolean hasWhere;
    public boolean isTautology;

    /** 归一化模板（SqlNormalizer） */
    public String template;

    public String hash;

    /** 模板是否被 2048 截断（截断后放行匹配精度下降） */
    public boolean templateTruncated;

    /** 命中的规则码（R1~R8，评估阶段填充） */
    public List<String> dangerRuleCodes = new ArrayList<>();

    /** 解析是否失败（失败 = fail-safe HIGH_RISK、不命中放行） */
    public boolean parseFailed;

    // ---- 规则评估所需的特征标记（解析阶段填充） ----

    /** 存储过程 / 动态 SQL 特征（R7 BLOCK） */
    public boolean callLike;

    /** DROP / TRUNCATE（R2） */
    public boolean dropOrTruncate;

    /** 破坏性 DDL：删列 / 改类型（R5） */
    public boolean destructiveDdl;

    /** 多表写：UPDATE/DELETE 带 JOIN 或 INSERT...SELECT（R8） */
    public boolean multiTableWrite;

    /** upsert 更新分支特征（ON DUPLICATE KEY UPDATE / ON CONFLICT DO UPDATE，复用 R1） */
    public boolean upsertBranch;

    /** 判定明细（落 judge_detail JSON） */
    public Map<String, Object> judgeDetail = new LinkedHashMap<>();

    /** 白名单命中（评估阶段由 Service 查询后回填） */
    public boolean whitelistHit;
}
