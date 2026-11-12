package cn.infocenter.domain.enums;

/**
 * 目标数据库类型。
 *
 * <p>一期支持 MySQL 与 SQL Server；PostgreSQL 二期。
 */
public enum DbType {

    /** MySQL */
    MYSQL("MySQL"),
    /** SQL Server */
    SQLSERVER("SQL Server");

    private final String desc;

    DbType(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /** MySQL 默认端口 */
    public int defaultPort() {
        return this == SQLSERVER ? 1433 : 3306;
    }
}
