package cn.infocenter.domain.enums;

/**
 * 语句类型（{@code ticket_sql.statement_type}）。
 */
public enum StatementType {

    /** 查询 */
    SELECT("查询"),
    /** 插入 */
    INSERT("插入"),
    /** 更新 */
    UPDATE("更新"),
    /** 删除 */
    DELETE("删除"),
    /** DDL（隐式提交，不可整体回滚） */
    DDL("DDL"),
    /** 其他 / 无法识别（fail-safe 按高危处理） */
    OTHER("其他");

    private final String desc;

    StatementType(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /** 是否为写操作 */
    public boolean isWrite() {
        return this != SELECT;
    }
}
