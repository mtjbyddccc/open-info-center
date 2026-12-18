package cn.infocenter.ticket.assess;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * SQL 归一化与哈希 —— 「语句放行名单」（D14）的匹配键生成器。
 *
 * <p><b>目标</b>：同一条语句换字面量（{@code WHERE id=42} vs {@code WHERE id=43}）
 * 必须归一为同一模板，从而命中放行名单免审；而结构不同的语句绝不互相污染。
 *
 * <p>实现：优先走 jsqlparser AST 反解析（{@code ExpressionDeParser} 把所有字面量替换为 {@code ?}），
 * 解析失败的语句退化为「去注释 + 空白归一 + 小写」的正则兜底——模板语义变弱（哈希仍稳定），
 * 该条语句不会误命中放行名单（fail-safe）。
 *
 * <p>模板最终形态：小写、注释剥离、字面量占位、空白归一，与 {@code ticket_sql.stmt_template} 列一致；
 * {@code stmt_hash = SHA-256(stmt_template)} 小写 hex（64 字符，对齐 {@code CHAR(64)}）。
 */
public final class SqlNormalizer {

    private SqlNormalizer() {
    }

    /** {@code ticket_sql.stmt_template} 列宽 */
    public static final int TEMPLATE_MAX_LEN = 2048;

    /** 行注释 / 块注释剥离（兜底通道用） */
    private static final Pattern LINE_COMMENT = Pattern.compile("--[^\\n]*");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /**
     * 归一化单条语句：
     * <ol>
     *   <li>AST 通道：字面量 → {@code ?}，IN 列表 → {@code IN (?)}，其余结构原样反解析；</li>
     *   <li>整体小写 + 空白归一；</li>
     *   <li>超过 {@value #TEMPLATE_MAX_LEN} 字符截断（截断后 hash 仍稳定，但放行匹配精度下降，
     *       调用方在 judgeDetail 标记 {@code templateTruncated}）。</li>
     * </ul>
     *
     * @param statementText 单条语句原文（不含分号）
     * @param parseFailed   解析是否失败（失败走正则兜底）
     * @return 归一化模板
     */
    public static String normalize(String statementText, boolean parseFailed) {
        String text = statementText == null ? "" : statementText.trim();
        if (parseFailed) {
            return fallback(text);
        }
        try {
            net.sf.jsqlparser.statement.Statement stmt =
                    net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(stripComments(statementText));
            StringBuilder sb = new StringBuilder();
            /*
             * AST 通道：所有常量字面量反解析为 ?（jsqlparser 5.x 的 visitor 接口是
             * 泛型 <S> StringBuilder visit(X, S)，覆盖 <S> 版本才会被多态分发；
             * 4.x 的 void visit(X) 在 5.x 已不是分发入口）。IN 列表归一：任意长度 → 单个 ?。
             */
            net.sf.jsqlparser.util.deparser.ExpressionDeParser exprDeParser =
                    new net.sf.jsqlparser.util.deparser.ExpressionDeParser(null, sb) {
                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.StringValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.LongValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.DoubleValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.NullValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.DateValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.TimeValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.TimestampValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(net.sf.jsqlparser.expression.HexValue v, S ctx) {
                            return sb.append('?');
                        }

                        @Override
                        public <S> StringBuilder visit(
                                net.sf.jsqlparser.expression.operators.relational.ExpressionList<?> list, S ctx) {
                            // IN 列表归一：任意长度 → 单个 ?
                            return sb.append('?');
                        }
                    };
            net.sf.jsqlparser.util.deparser.SelectDeParser selectDeParser =
                    new net.sf.jsqlparser.util.deparser.SelectDeParser(exprDeParser, sb);
            exprDeParser.setSelectVisitor(selectDeParser);
            net.sf.jsqlparser.util.deparser.StatementDeParser statementDeParser =
                    new net.sf.jsqlparser.util.deparser.StatementDeParser(exprDeParser, selectDeParser, sb);
            stmt.accept(statementDeParser);
            return fallback(sb.toString());
        } catch (Exception e) {
            // AST 通道未覆盖的语法节点 → 弱归一兜底（该条不参与放行精确匹配）
            return fallback(text);
        }
    }

    /**
     * 模板兜底/收尾处理：剥注释 → 小写 → 空白归一 → 截断。
     *
     * <p>字面量归一由 {@link SqlAssessor} 在 AST 通道完成后再交给本方法收尾；
     * 直接传入原文时等价于「不替换字面量」的弱归一（解析失败场景）。
     */
    public static String fallback(String text) {
        String t = stripComments(text == null ? "" : text);
        t = t.toLowerCase().replaceAll("\\s+", " ").trim();
        if (t.length() > TEMPLATE_MAX_LEN) {
            t = t.substring(0, TEMPLATE_MAX_LEN);
        }
        return t;
    }

    /** SHA-256 hex 小写（64 字符） */
    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 剥行注释与块注释（字符串字面量内的 `--` 极少出现在 DML 中，兜底处理可接受） */
    public static String stripComments(String sql) {
        if (sql == null) {
            return "";
        }
        String t = LINE_COMMENT.matcher(sql).replaceAll(" ");
        t = BLOCK_COMMENT.matcher(t).replaceAll(" ");
        return t;
    }
}
