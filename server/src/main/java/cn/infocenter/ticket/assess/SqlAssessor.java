package cn.infocenter.ticket.assess;

import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.enums.StatementType;
import cn.infocenter.domain.enums.StmtClass;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.alter.AlterExpression;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectBody;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.truncate.Truncate;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import net.sf.jsqlparser.statement.drop.Drop;
import net.sf.jsqlparser.statement.create.table.CreateTable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * 判定内核 —— 「服务端重做解析」红线的实现（模型 B：不信任客户端给的任何等级结论）。
 *
 * <p>判定链路（对齐 db_design 03 域 §2，**顺序即语义**）：
 * <ol>
 *   <li>分句解析（jsqlparser；失败 fail-safe 判 HIGH_RISK 继续走，不拦截）；</li>
 *   <li>逐条分类 / 提取特征（类型、目标表、WHERE、恒真、危险特征）；</li>
 *   <li>规则评估（{@link DangerRules}：R1/R2/R5/R8 ESCALATE，R7 BLOCK）；</li>
 *   <li>放行名单（调用方注入命中判定，保持本类零 DB 依赖可单测）；</li>
 *   <li>整单汇总（最严等级 / writeCount / isFullTable）。</li>
 * </ol>
 *
 * <p><b>本期边界</b>：影响行数预估（EXPLAIN）依赖目标库连通性，恒 {@code null}（契约 nullable）。
 */
public final class SqlAssessor {

    private SqlAssessor() {
    }

    /**
     * 放行名单判定器：返回 true 表示该语句模板已被放行（免审）。
     * Service 层用 {@code TicketSqlMapper.selectWhitelistHit} 实现；单测传 (t,h) -&gt; false。
     */
    public interface WhitelistMatcher extends BiPredicate<String, String> {
    }

    /**
     * 解析并判定整段 SQL（兼容旧签名：按分号切分多语句）。
     *
     * <p>等价于 {@code parse(raw, whitelist, whitelistEnabled, true, ";")}。
     *
     * @param rawSql        原文（分号分隔多语句）
     * @param whitelist     放行名单判定器（targetTable, stmtHash）→ 是否命中
     * @param whitelistEnabled 该库放行名单开关（关 = 全部语句需审批）
     * @return 逐条解析产物
     */
    public static List<SqlParseItem> parse(String raw, WhitelistMatcher whitelist, boolean whitelistEnabled) {
        return parse(raw, whitelist, whitelistEnabled, true, ";");
    }

    /**
     * 解析并判定整段 SQL（多语句开关 + 自定义分隔符）。
     *
     * @param raw            原文
     * @param whitelist      放行名单判定器（targetTable, stmtHash）→ 是否命中
     * @param whitelistEnabled 该库放行名单开关（关 = 全部语句需审批）
     * @param multiStatement 多语句模式：true 时按 delimiter 切分逐条判定；
     *                       false 时整段按单条语句判定（文本中的分号不作为分隔符）
     * @param delimiter      多语句分隔符（multiStatement=true 时使用，调用方保证非空；先切分后剥注释）
     */
    public static List<SqlParseItem> parse(String raw, WhitelistMatcher whitelist, boolean whitelistEnabled,
                                           boolean multiStatement, String delimiter) {
        List<SqlParseItem> items = new ArrayList<>();
        List<String> segments = multiStatement ? splitStatements(raw, delimiter) : singleStatement(raw);
        int seq = 0;
        for (String segment : segments) {
            seq++;
            SqlParseItem item = parseOne(seq, segment);
            DangerRules.evaluate(item, segments.size());
            // 放行名单：模板未截断 + 开关开启 + 查询命中
            if (whitelist != null && whitelistEnabled && !item.templateTruncated && !item.parseFailed) {
                item.whitelistHit = whitelist.test(item.targetTable, item.hash);
            }
            items.add(item);
        }
        return items;
    }

    /**
     * 分句：先按分隔符整体切割，再逐段剥注释（分隔符优先于 SQL 语法——
     * 用户声明用什么分就用什么分，语句内部的分号/注释符不被误伤）。
     * 空段跳过。
     */
    static List<String> splitStatements(String raw, String delimiter) {
        List<String> out = new ArrayList<>();
        String t = raw == null ? "" : raw;
        String d = (delimiter == null || delimiter.isBlank()) ? ";" : delimiter;
        for (String part : t.split(java.util.regex.Pattern.quote(d), -1)) {
            String seg = SqlNormalizer.stripComments(part).trim();
            if (!seg.isEmpty()) {
                out.add(seg);
            }
        }
        return out;
    }

    /** 单语句模式：整段就是一条 SQL，只剥注释、去首尾空白，不切分 */
    static List<String> singleStatement(String raw) {
        List<String> out = new ArrayList<>();
        String seg = SqlNormalizer.stripComments(raw == null ? "" : raw).trim();
        if (!seg.isEmpty()) {
            out.add(seg);
        }
        return out;
    }

    /** 解析单条语句，填充全部特征 */
    private static SqlParseItem parseOne(int seq, String sqlText) {
        SqlParseItem item = new SqlParseItem();
        item.seqNo = seq;
        item.sqlText = sqlText;

        Statement stmt = null;
        try {
            stmt = CCJSqlParserUtil.parse(SqlNormalizer.stripComments(sqlText));
        } catch (Exception e) {
            item.parseFailed = true;
            item.judgeDetail.put("parseFailed", true);
            item.judgeDetail.put("reason", shortReason(e));
        }

        if (stmt instanceof net.sf.jsqlparser.statement.select.Select sel) {
            item.statementType = StatementType.SELECT;
            extractSelect(sel, item);
        } else if (stmt instanceof Update u) {
            item.statementType = StatementType.UPDATE;
            extractUpdate(u, item);
        } else if (stmt instanceof Delete d) {
            item.statementType = StatementType.DELETE;
            extractDelete(d, item);
        } else if (stmt instanceof net.sf.jsqlparser.statement.insert.Insert ins) {
            item.statementType = StatementType.INSERT;
            extractInsert(ins, item);
        } else if (stmt instanceof CreateTable || stmt instanceof Alter || stmt instanceof Drop
                || stmt instanceof Truncate) {
            item.statementType = StatementType.DDL;
            extractDdl(stmt, item);
        } else if (stmt != null) {
            // Call / Execute / DeclareStatement 等 —— 存储过程与动态 SQL，R7 BLOCK
            item.statementType = StatementType.OTHER;
            item.callLike = true;
            item.targetTable = "unknown";
            item.judgeDetail.put("r7", "存储过程/动态 SQL 不允许进工单");
        }
        // stmt == null：解析失败，statementType 保持 OTHER、callLike=false（不 BLOCK，fail-safe HIGH_RISK）

        // 文本层兜底：解析器不认识的 CALL / EXEC / sp_ 仍必须判 R7。
        // 否则「解析失败 → HIGH_RISK」会被当成普通高危语句放行进审批，绕过「BLOCK 直接拒绝」的红线。
        if (!item.callLike) {
            String lead = SqlAssessor.firstWord(sqlText);
            if ("CALL".equals(lead) || "EXEC".equals(lead) || "EXECUTE".equals(lead)
                    || "DECLARE".equals(lead) || "PREPARE".equals(lead)) {
                item.statementType = StatementType.OTHER;
                item.callLike = true;
                item.targetTable = "unknown";
                item.judgeDetail.put("r7", "存储过程/动态 SQL 不允许进工单（文本层识别：" + lead + "）");
            }
        }

        failSafeClassify(item);
        normalizeAndHash(item);
        return item;
    }

    /** 取首个大写单词（跳过前导空白与括号），供文本层识别 CALL / EXEC 等 */
    static String firstWord(String sql) {
        String t = SqlNormalizer.stripComments(sql == null ? "" : sql);
        int i = 0;
        int n = t.length();
        while (i < n && !Character.isLetter(t.charAt(i))) {
            i++;
        }
        int start = i;
        while (i < n && (Character.isLetterOrDigit(t.charAt(i)) || t.charAt(i) == '_')) {
            i++;
        }
        return t.substring(start, i).toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------
    // 各语句类型提取
    // ------------------------------------------------------------------

    private static void extractSelect(Select sel, SqlParseItem item) {
        PlainSelect ps = firstPlainSelect(sel);
        if (ps == null) {
            return;
        }
        item.targetTable = tableName(ps.getFromItem());
        item.readTables = joinTables(ps);
        item.hasWhere = ps.getWhere() != null;
        item.whereClause = ps.getWhere() == null ? null : ps.getWhere().toString();
        item.isTautology = ps.getWhere() != null && DangerRules.isTautology(item.whereClause);
        // 纯只读语句等级恒 READ_ONLY（无写目标）
        item.stmtClass = StmtClass.READ_ONLY;
    }

    private static void extractUpdate(Update u, SqlParseItem item) {
        item.targetTable = u.getTable().getName().toLowerCase(Locale.ROOT);
        item.hasWhere = u.getWhere() != null;
        item.whereClause = u.getWhere() == null ? null : u.getWhere().toString();
        item.isTautology = u.getWhere() != null && DangerRules.isTautology(item.whereClause);
        // R8：多表写（UPDATE t1 JOIN t2 / 关联子查询由 readTables 体现）
        item.multiTableWrite = u.getJoins() != null && !u.getJoins().isEmpty();
        item.readTables = new ArrayList<>();
        if (u.getJoins() != null) {
            u.getJoins().forEach(j -> item.readTables.add(tableName(j.getRightItem())));
        }
        item.judgeDetail.put("setColumns", setColumns(u.getUpdateSets()));
        item.judgeDetail.put("estimate", "deferred");
    }

    private static void extractDelete(Delete d, SqlParseItem item) {
        item.targetTable = d.getTable().getName().toLowerCase(Locale.ROOT);
        item.hasWhere = d.getWhere() != null;
        item.whereClause = d.getWhere() == null ? null : d.getWhere().toString();
        item.isTautology = d.getWhere() != null && DangerRules.isTautology(item.whereClause);
        item.multiTableWrite = d.getJoins() != null && !d.getJoins().isEmpty();
        item.judgeDetail.put("estimate", "deferred");
    }

    private static void extractInsert(net.sf.jsqlparser.statement.insert.Insert ins, SqlParseItem item) {
        item.targetTable = ins.getTable().getName().toLowerCase(Locale.ROOT);
        item.hasWhere = false;
        // INSERT 本来就没有 WHERE 子句，「无 WHERE」是正常形态而非危险特征：
        // 显式标记 whereNotApplicable，让前端把它和 UPDATE/DELETE 的「无 WHERE（R1 危险）」区分开
        item.judgeDetail.put("whereNotApplicable", true);
        // R8 只针对 INSERT...SELECT（从别的表读数据写入本表），普通 INSERT...VALUES 不算跨表写。
        // 注意：jsqlparser 4.6 里 isUseValues() 已废弃且对两种写法都返回 false，getSelect() 也恒非 null，
        // 唯一可靠的区分是 selectBody 的具体类型 —— PlainSelect 才是 SELECT，ValuesStatement 是 VALUES。
        item.multiTableWrite = ins.getSelect() != null
                && ins.getSelect().getSelectBody() instanceof PlainSelect;
        if (ins.getColumns() != null) {
            List<String> cols = new ArrayList<>();
            ins.getColumns().forEach(c -> cols.add(c.getColumnName()));
            item.judgeDetail.put("insertColumns", cols);
        }
        item.judgeDetail.put("estimate", "deferred");
    }


    /** DDL 表名统一取小写纯表名（参数可能是 Table 或 String，反射处理避免版本 API 差异） */
    private static String tableLower(Object tableOrName) {
        if (tableOrName == null) {
            return "unknown";
        }
        String name;
        if (tableOrName instanceof net.sf.jsqlparser.schema.Table t) {
            name = t.getName();
        } else {
            name = String.valueOf(tableOrName);
        }
        if (name == null) {
            return "unknown";
        }
        int dot = name.lastIndexOf('.');
        return (dot >= 0 ? name.substring(dot + 1) : name).toLowerCase(Locale.ROOT);
    }

    private static void extractDdl(Statement stmt, SqlParseItem item) {
        // 目标表（jsqlparser 4.6：Drop/Truncate/CreateTable/Alter 的表名形态各异，统一工具方法处理）
        if (stmt instanceof Drop drop) {
            item.dropOrTruncate = true; // R2
            item.targetTable = tableLower(drop.getName());
        } else if (stmt instanceof Truncate tr) {
            item.dropOrTruncate = true; // R2
            item.targetTable = tableLower(tr.getTable());
        } else if (stmt instanceof CreateTable ct) {
            item.targetTable = tableLower(ct.getTable());
        } else if (stmt instanceof Alter alt) {
            item.targetTable = tableLower(alt.getTable());
            // R5：破坏性 ALTER（DROP COLUMN / 改列类型）
            for (AlterExpression ae : alt.getAlterExpressions()) {
                if (ae == null) {
                    continue;
                }
                // 删列：type 含 DROP 且有列名；改类型：colDataTypeList 非空（MODIFY/CHANGE 语法）
                // getAction 返回类型在 4.6 为非常量字符串包装，直接用子句文本做稳健匹配。
                // 列名取 getColumnName()：jsqlparser 4.6 对 DROP COLUMN 不填 getColOldName()（那是
                // CHANGE/ALTER COLUMN 的旧列名），只查旧名会把「删列」漏判成非破坏性。
                String op = ae.toString().toUpperCase(Locale.ROOT);
                boolean dropColumn = op.contains("DROP")
                        && (ae.getColumnName() != null || ae.getColOldName() != null);
                boolean modifyType = ae.getColDataTypeList() != null && !ae.getColDataTypeList().isEmpty()
                        && (op.contains("MODIFY") || op.contains("CHANGE"));
                if (dropColumn || modifyType) {
                    item.destructiveDdl = true;
                    break;
                }
            }
        }
        item.hasWhere = false;
        item.judgeDetail.put("ddl", item.statementType.name());
        if (item.destructiveDdl) {
            item.judgeDetail.put("r5", "破坏性 DDL（删列/改类型）");
        }
    }

    // ------------------------------------------------------------------
    // 通用工具
    // ------------------------------------------------------------------

    /** SELECT 主体（嵌套 select 忽略，取最外层） */
    private static PlainSelect firstPlainSelect(Select sel) {
        if (sel.getSelectBody() instanceof PlainSelect ps) {
            return ps;
        }
        return null;
    }

    /** FROM 主表名（小写纯表名；子查询/函数返回 unknown） */
    private static String tableName(net.sf.jsqlparser.statement.select.FromItem fromItem) {
        if (fromItem == null) {
            return "unknown";
        }
        if (fromItem instanceof net.sf.jsqlparser.schema.Table t) {
            String name = t.getName();
            int dot = name.lastIndexOf('.');
            return (dot >= 0 ? name.substring(dot + 1) : name).toLowerCase(Locale.ROOT);
        }
        return "unknown";
    }

    /** JOIN 的其它表（FROM 子查询跳过） */
    private static List<String> joinTables(PlainSelect ps) {
        List<String> out = new ArrayList<>();
        if (ps.getJoins() != null) {
            ps.getJoins().forEach(j -> {
                String n = tableName(j.getRightItem());
                if (!"unknown".equals(n)) {
                    out.add(n);
                }
            });
        }
        return out;
    }

    /** UPDATE SET 列清单（落 set_columns JSON） */
    private static List<String> setColumns(List<UpdateSet> sets) {
        List<String> cols = new ArrayList<>();
        if (sets != null) {
            sets.forEach(us -> us.getColumns().forEach(c -> cols.add(c.getColumnName())));
        }
        return cols;
    }

    /** fail-safe 等级：解析失败 / OTHER（非 R7 场景）/ 未知表 → HIGH_RISK；写语句缺目标表 → HIGH_RISK */
    private static void failSafeClassify(SqlParseItem item) {
        if (item.parseFailed) {
            item.stmtClass = StmtClass.HIGH_RISK;
            return;
        }
        boolean isWrite = item.statementType != StatementType.SELECT;
        if (isWrite && ("unknown".equals(item.targetTable) || item.targetTable == null)) {
            item.stmtClass = StmtClass.HIGH_RISK;
            item.judgeDetail.put("failSafe", "目标表未知");
        }
    }

    /** 归一化模板 + hash（SqlNormalizer） */
    private static void normalizeAndHash(SqlParseItem item) {
        // 解析成功的写语句在 template 前做字面量替换（AST 通道）；
        // 模板形态：结构保留 + 字面量 ? + 小写 + 空白归一
        String normalized = SqlNormalizer.normalize(item.sqlText, item.parseFailed);
        if (normalized.length() > SqlNormalizer.TEMPLATE_MAX_LEN) {
            item.templateTruncated = true;
            item.judgeDetail.put("templateTruncated", true);
        }
        item.template = normalized;
        item.hash = SqlNormalizer.sha256Hex(normalized);
    }

    private static String shortReason(Exception e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.length() > 120 ? m.substring(0, 120) : m;
    }
}
