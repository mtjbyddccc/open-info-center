package cn.infocenter.excelimport;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Excel 导入标识符清洗（V24）—— Excel 表头 / 表名 → 合法 SQL 标识符。
 *
 * <p><b>注入防线（第一层）</b>：标识符先按白名单字符集清洗（非白名单字符整体替换为 {@code _}，
 * 掐掉引号 / 分号 / 注释符 / schema 分隔符），再由 DdlBuilder 用反引号 / 方括号包裹 —— 双保险。
 * <b>数据值一律走 PreparedStatement 参数</b>，不经本类。
 */
public final class IdentifierSanitizer {

    private IdentifierSanitizer() {
    }

    /** 标识符最大长度（MySQL 64 / SQL Server 128，统一取保守值 64） */
    public static final int MAX_IDENTIFIER_LEN = 64;

    /** MySQL + SQL Server 常用保留字（命中加 {@code _col} 后缀；包裹后本已安全，此处双保险） */
    private static final Set<String> RESERVED = Set.of(
            "order", "group", "key", "desc", "asc", "user", "table", "index", "select", "insert",
            "update", "delete", "from", "where", "join", "left", "right", "inner", "outer", "on",
            "and", "or", "not", "null", "like", "in", "between", "case", "when", "then", "else",
            "end", "as", "by", "having", "limit", "offset", "union", "all", "distinct", "values",
            "into", "set", "create", "drop", "alter", "table", "index", "view", "primary", "foreign",
            "constraint", "default", "check", "unique", "references", "column", "database", "schema",
            "table", "grant", "revoke", "usage", "condition", "name", "type", "status", "level");

    private static final String ALLOWED = "A-Za-z0-9_\\u4e00-\\u9fa5";

    /**
     * 列名 sanitize。
     *
     * <ol>
     *   <li>trim；空白表头 → {@code col_N}（按 1 起序号）；</li>
     *   <li>非白名单字符 → {@code _}，连续 {@code _} 压缩，首尾 {@code _} 去除；</li>
     *   <li>首字符为数字 → 前缀 {@code c_}；</li>
     *   <li>截断 64 字符；</li>
     *   <li>重名 → {@code _2}、{@code _3} 后缀；</li>
     *   <li>保留字 → {@code _col} 后缀。</li>
     * </ul>
     *
     * @return {@code name}（sanitize 后）+ {@code renamed}（是否与原始表头不同）
     */
    public static SanitizedColumn sanitizeColumn(String rawHeader, int index) {
        String raw = rawHeader == null ? "" : rawHeader.trim();
        String base = raw.replaceAll("[^" + ALLOWED + "]", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        if (base.isEmpty()) {
            base = "col_" + (index + 1);
        }
        if (base.matches("^\\d.*")) {
            base = "c_" + base;
        }
        if (base.length() > MAX_IDENTIFIER_LEN) {
            base = base.substring(0, MAX_IDENTIFIER_LEN);
        }
        if (RESERVED_LOWER.contains(base.toLowerCase())) {
            base = base + "_col";
        }
        // 重名消解由调用方在批量上下文里做（列与列之间），本方法只做单列合法化
        boolean renamed = !base.equals(rawHeader == null ? "" : rawHeader.trim());
        return new SanitizedColumn(base, renamed);
    }

    /**
     * 表名 sanitize：比列名更严 —— 不允许中文（目标业务库建议 ASCII 标识符），
     * 并显式剥掉 {@code . [ ] ; ' " \` -} 等（防 schema 前缀注入 / 标识符逃逸）。
     */
    public static String sanitizeTableName(String raw) {
        String t = raw == null ? "" : raw.trim();
        // 剥掉可能的扩展名
        int dot = t.lastIndexOf('.');
        if (dot > 0) {
            t = t.substring(0, dot);
        }
        t = t.replaceAll("[^A-Za-z0-9_]", "_").replaceAll("_+", "_").replaceAll("^_+|_+$", "");
        if (t.isEmpty()) {
            t = "excel_import";
        }
        if (t.matches("^\\d.*")) {
            t = "t_" + t;
        }
        if (t.length() > MAX_IDENTIFIER_LEN) {
            t = t.substring(0, MAX_IDENTIFIER_LEN);
        }
        if (RESERVED_LOWER.contains(t.toLowerCase())) {
            t = t + "_tbl";
        }
        return t;
    }

    /** 生成不冲突的表名建议：原名 / 原名_1 / 原名_2 …（exists 测到不冲突为止） */
    public static String suggestUnique(String base, java.util.function.Predicate<String> exists) {
        if (!exists.test(base)) {
            return base;
        }
        for (int i = 1; i < 100; i++) {
            String candidate = base + "_" + i;
            if (!exists.test(candidate)) {
                return candidate;
            }
        }
        return base + "_" + System.currentTimeMillis();
    }

    /** 列名批量去重（保持顺序，重名加 _2/_3） */
    public static java.util.List<String> dedupeColumns(java.util.List<String> names) {
        java.util.List<String> out = new java.util.ArrayList<>(names.size());
        java.util.Set<String> used = new LinkedHashSet<>();
        for (String n : names) {
            String candidate = n;
            int i = 1;
            while (used.contains(candidate.toLowerCase())) {
                i++;
                candidate = n + "_" + i;
            }
            used.add(candidate);
            out.add(candidate);
        }
        return out;
    }

    /** 单列 sanitize 结果 */
    public record SanitizedColumn(String name, boolean renamed) {
    }

    /** 小写保留字集合（命中判定用；声明须在 RESERVED 之后） */
    private static final java.util.Set<String> RESERVED_LOWER = RESERVED.stream()
            .map(String::toLowerCase).collect(java.util.stream.Collectors.toUnmodifiableSet());
}
