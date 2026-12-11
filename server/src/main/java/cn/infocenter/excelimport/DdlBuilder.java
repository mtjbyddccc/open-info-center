package cn.infocenter.excelimport;

import cn.infocenter.domain.enums.DbType;
import lombok.Builder;

import java.util.List;

/**
 * 方言 DDL 生成器（V24）—— 由列画像生成 CREATE TABLE。
 *
 * <p>口径（契约 07-excel-import.md §DDL）：
 * <ul>
 *   <li>MySQL：InnoDB + utf8mb4_0900_ai_ci；自增 {@code id BIGINT UNSIGNED} 主键 + {@code created_at}；
 *       中文表头进列 COMMENT；</li>
 *   <li>SQL Server：IDENTITY 主键 + NVARCHAR / DATETIME2 / SYSDATETIME；</li>
 *   <li>不加二级索引（导入阶段索引只拖慢写入，由用户后续按需加）；</li>
 *   <li>标识符已由 {@link IdentifierSanitizer} 清洗，这里反引号 / 方括号包裹做主防线，
 *       {@code sanitizeBracketIdent} 剥残留括号防逃逸。</li>
 * </ul>
 */
public final class DdlBuilder {

    private DdlBuilder() {
    }

    /** DDL 生成的列定义（kind/length/precision/scale 来自 {@link ExcelTypeInferencer.ColumnProfile}） */
    public record Col(String name, String header, ExcelTypeInferencer.Kind kind,
                      int length, int precision, int scale, boolean nullable) {

        /** 由推断画像构造 */
        public static Col of(String name, String header, ExcelTypeInferencer.ColumnProfile p) {
            return new Col(name, header, p.kind(), p.length(), p.precision(), p.scale(), p.nullable());
        }
    }

    /**
     * 生成 CREATE TABLE。
     *
     * @param dbType         目标方言
     * @param schema         SQL Server 的 schema（空 → dbo）；MySQL 忽略（连接 URL 已限定库）
     * @param tableName      已 sanitize 的表名
     * @param cols           列定义（顺序即 Excel 列序）
     * @param sourceFileName 原始文件名（进表 COMMENT 溯源）
     */
    public static String buildCreateTable(DbType dbType, String schema, String tableName,
                                          List<Col> cols, String sourceFileName) {
        StringBuilder sb = new StringBuilder();
        if (dbType == DbType.SQLSERVER) {
            String sch = schema == null || schema.isBlank() ? "dbo" : schema;
            sb.append("CREATE TABLE [").append(sanitizeBracketIdent(sch)).append("].[")
                    .append(sanitizeBracketIdent(tableName)).append("] (\n");
            sb.append("  [id] BIGINT IDENTITY(1,1) NOT NULL PRIMARY KEY,\n");
            for (Col c : cols) {
                sb.append("  [").append(sanitizeBracketIdent(c.name())).append("] ")
                        .append(sqlServerTypeOf(c)).append(c.nullable() ? " NULL" : " NOT NULL")
                        .append(",\n");
            }
            sb.append("  [created_at] DATETIME2 NOT NULL DEFAULT SYSDATETIME()\n)");
        } else {
            sb.append("CREATE TABLE `").append(tableName).append("` (\n");
            sb.append("  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键（平台生成）',\n");
            for (Col c : cols) {
                sb.append("  `").append(c.name()).append("` ").append(mySqlTypeOf(c))
                        .append(c.nullable() ? " NULL" : " NOT NULL");
                if (c.header() != null && !c.header().isBlank()) {
                    sb.append(" COMMENT '").append(c.header().replace("'", "''").replace("\\", "\\\\")).append("'");
                }
                sb.append(",\n");
            }
            sb.append("  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '导入时间',\n");
            sb.append("  PRIMARY KEY (`id`)\n");
            sb.append(") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='Excel导入 ")
                    .append(sourceFileName == null ? "" : sourceFileName.replace("'", "''")).append("'");
        }
        return sb.append(";").toString();
    }

    /** 方言列型（统一入口；INSERT 校验与展示用） */
    public static String columnDbType(Col c, DbType dbType) {
        return dbType == DbType.SQLSERVER ? sqlServerTypeOf(c) : mySqlTypeOf(c);
    }

    private static String mySqlTypeOf(Col c) {
        return switch (c.kind()) {
            case INT -> "INT";
            case BIGINT -> "BIGINT";
            case DECIMAL -> "DECIMAL(" + c.precision() + "," + c.scale() + ")";
            case DATETIME -> "DATETIME";
            case BOOL -> "TINYINT(1)";
            case TEXT -> c.length() == 0 ? "TEXT" : "VARCHAR(" + c.length() + ")";
        };
    }

    private static String sqlServerTypeOf(Col c) {
        return switch (c.kind()) {
            case INT -> "INT";
            case BIGINT -> "BIGINT";
            case DECIMAL -> "DECIMAL(" + c.precision() + "," + c.scale() + ")";
            case DATETIME -> "DATETIME2";
            case BOOL -> "BIT";
            case TEXT -> c.length() == 0 ? "NVARCHAR(MAX)" : "NVARCHAR(" + c.length() + ")";
        };
    }

    /** 方括号内标识符兜底（已 sanitize，此处剥残留 ] 防逃逸） */
    private static String sanitizeBracketIdent(String s) {
        return s == null ? "" : s.replace("[", "").replace("]", "");
    }
}
