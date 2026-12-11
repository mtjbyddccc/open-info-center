package cn.infocenter.excelimport;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.List;

/**
 * Excel 列类型推断器（V24）—— 采样逐列分类，全列一致才命中精确型，否则退化 TEXT。
 *
 * <p>口径（契约 07-excel-import.md §类型推断）：
 * <ul>
 *   <li>空白单元格不计类型只记 null；含 NULL → 列可空；全空列 → TEXT 长度 255 可空；</li>
 *   <li>数值家族内部可兼容升级：INT → BIGINT → DECIMAL；数值列混入日期 / 布尔 / 文本 → 退化 TEXT；</li>
 *   <li>日期 / 布尔与任何异类混列 → TEXT（EasyExcel 已把日期单元格转为 Date/LocalDateTime，
 *       字符串再按常见格式嗅探）；</li>
 *   <li>TEXT 长度 = 样本最大长 × 1.5，向上取 10/50/255/500 档，超过 500 视为长文本（length=0 表示 MAX/TEXT）。</li>
 * </ul>
 *
 * <p>纯函数、无副作用，可直接单测。
 */
public final class ExcelTypeInferencer {

    private ExcelTypeInferencer() {
    }

    /** 推断出的抽象类型（方言映射见 {@link DdlBuilder#toDbType}） */
    public enum Kind {
        INT, BIGINT, DECIMAL, DATETIME, BOOL, TEXT
    }

    /**
     * 单列推断结果。
     *
     * @param kind     抽象类型
     * @param length   TEXT 的 VARCHAR 长度（0 = 超长，用 TEXT/NVARCHAR(MAX)）
     * @param precision DECIMAL 精度（非 DECIMAL 恒 0）
     * @param scale    DECIMAL 小数位
     * @param nullable 采样中含空白 → 可空
     * @param allNull  全部为空（→ VARCHAR(255) NULL）
     */
    public record ColumnProfile(Kind kind, int length, int precision, int scale,
                                boolean nullable, boolean allNull) {
    }

    private static final DateTimeFormatter[] DATE_FORMATS = {
            DateTimeFormatter.ofPattern("yyyy-M-d"),
            DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("yyyy-M-d H:m"),
            DateTimeFormatter.ofPattern("yyyy/M/d H:m"),
            DateTimeFormatter.ofPattern("yyyy-M-d H:m:s"),
            DateTimeFormatter.ofPattern("H:m:s"),
    };

    /**
     * 对一列采样值推断类型（空白单元格跳过、只记 null 计数）。
     */
    public static ColumnProfile infer(List<Object> values) {
        Kind kind = null;
        boolean sawNull = false;
        int maxLen = 0;
        int maxIntDigits = 0;
        int maxScale = 0;
        boolean sawValue = false;

        for (Object v : values) {
            if (isEmpty(v)) {
                sawNull = true;
                continue;
            }
            sawValue = true;
            Kind k = classify(v);
            if (k == Kind.TEXT) {
                String s = String.valueOf(v).trim();
                if (s.length() > maxLen) {
                    maxLen = s.length();
                }
            }
            if (isNumericKind(k)) {
                // 数值精度取样本极值（整数位数 + 小数位），DECIMAL(p,s) 生成用
                BigDecimal bd = toBigDecimal(v);
                if (bd != null) {
                    int digits = Math.max(1, bd.precision() - Math.max(0, bd.scale()));
                    if (digits > maxIntDigits) {
                        maxIntDigits = digits;
                    }
                    if (bd.scale() > maxScale) {
                        maxScale = bd.scale();
                    }
                }
            }
            if (kind == null || kind == k) {
                kind = k;
                continue;
            }
            // 数值家族内部可兼容升级，其它混列一律退 TEXT
            if (isNumericKind(kind) && isNumericKind(k)) {
                if (numRank(k) > numRank(kind)) {
                    kind = k;
                }
            } else {
                kind = Kind.TEXT;
            }
        }

        Kind eff = kind == null ? Kind.TEXT : kind;
        boolean allNull = !sawValue;
        if (allNull) {
            // 全空列 → VARCHAR(255) NULL
            return new ColumnProfile(Kind.TEXT, 255, 0, 0, true, true);
        }
        int precision = 0;
        int scale = 0;
        if (eff == Kind.DECIMAL) {
            precision = Math.min(38, maxIntDigits + 2 + maxScale);
            scale = Math.min(10, maxScale);
        }
        int len = eff == Kind.TEXT ? varcharLen(maxLen) : (eff == Kind.BOOL ? 1 : 0);
        return new ColumnProfile(eff, len, precision, scale, sawNull, false);
    }

    /** 空白单元格（null / 空白串） */
    private static boolean isEmpty(Object v) {
        return v == null || (v instanceof String s && s.isBlank());
    }

    private static BigDecimal toBigDecimal(Object v) {
        if (v instanceof BigDecimal bd) {
            return bd;
        }
        return new BigDecimal(String.valueOf(v));
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 单值分类（EasyExcel 传入类型：String / Double / Boolean / Date / LocalDateTime / BigDecimal…） */
    private static Kind classify(Object v) {
        if (v instanceof Date || v instanceof LocalDateTime || v instanceof LocalDate
                || v instanceof LocalTime || v instanceof java.time.OffsetDateTime) {
            return Kind.DATETIME;
        }
        if (v instanceof Boolean) {
            return Kind.BOOL;
        }
        if (v instanceof Number) {
            return classifyNumber(v);
        }
        String s = String.valueOf(v).trim();
        if (s.matches("[+-]?\\d{1,18}")) {
            try {
                long l = Long.parseLong(s);
                return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? Kind.INT : Kind.BIGINT;
            } catch (NumberFormatException ignore) {
                // 19 位整数，落 DECIMAL
            }
        }
        try {
            new BigDecimal(s);
            return Kind.DECIMAL;
        } catch (Exception ignore) {
            // 非数值
        }
        if (isDateLike(s)) {
            return Kind.DATETIME;
        }
        if (isBoolLike(s)) {
            return Kind.BOOL;
        }
        return Kind.TEXT;
    }

    private static Kind classifyNumber(Object v) {
        if (v instanceof Float || v instanceof Double) {
            double d = ((Number) v).doubleValue();
            if (d == Math.floor(d) && !Double.isInfinite(d) && Math.abs(d) < 9.2e18) {
                return (d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) ? Kind.INT : Kind.BIGINT;
            }
            return Kind.DECIMAL;
        }
        if (v instanceof BigDecimal bd) {
            if (bd.scale() <= 0) {
                try {
                    long l = bd.longValueExact();
                    return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? Kind.INT : Kind.BIGINT;
                } catch (ArithmeticException ignore) {
                    return Kind.DECIMAL;
                }
            }
            return Kind.DECIMAL;
        }
        if (v instanceof Long l) {
            return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? Kind.INT : Kind.BIGINT;
        }
        if (v instanceof Integer i) {
            return Kind.INT;
        }
        return Kind.DECIMAL;
    }

    private static boolean isNumericKind(Kind k) {
        return k == Kind.INT || k == Kind.BIGINT || k == Kind.DECIMAL;
    }

    /** 数值家族优先级：INT < BIGINT < DECIMAL */
    private static int numRank(Kind k) {
        return switch (k) {
            case INT -> 0;
            case BIGINT -> 1;
            case DECIMAL -> 2;
            default -> -1;
        };
    }

    private static boolean isDateLike(String s) {
        for (DateTimeFormatter f : DATE_FORMATS) {
            try {
                f.parse(s);
                return true;
            } catch (DateTimeParseException ignore) {
                // 尝试下一个格式
            }
        }
        return false;
    }

    private static boolean isBoolLike(String s) {
        return switch (s.toLowerCase()) {
            case "true", "false", "y", "n", "yes", "no", "是", "否" -> true;
            default -> false;
        };
    }

    /** TEXT 列的 VARCHAR 长度：样本最大长 × 1.5 向上取档（10/50/255/500），超 500 → 长文本 */
    private static int varcharLen(int maxLen) {
        int need = (int) Math.ceil(maxLen * 1.5);
        if (need <= 10) {
            return 10;
        }
        if (need <= 50) {
            return 50;
        }
        if (need <= 255) {
            return 255;
        }
        if (need <= 500) {
            return 500;
        }
        return 0; // 0 = 长文本（TEXT / NVARCHAR(MAX)）
    }
}
