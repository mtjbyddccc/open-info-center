package cn.infocenter.domain.enums;

/**
 * 数据源账号类型。
 *
 * <p><b>安全约束</b>：只有 {@link #RO_READONLY} 可以下发到客户端；
 * {@link #RW_EXEC} / {@link #RW_ADMIN} 账号<b>绝不下发客户端</b>，
 * 只由服务端 Executor 在服务端直连使用。
 */
public enum CredType {

    /** 只读账号：只能查，工作台用它 */
    RO_READONLY("只读账号"),
    /** 变更账号：能改数据，仅服务端执行工单时使用 */
    RW_EXEC("变更账号"),
    /** 平台管理账号：仅服务端使用 */
    RW_ADMIN("平台管理账号");

    private final String desc;

    CredType(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /** 是否允许下发到客户端 */
    public boolean isClientDistributable() {
        return this == RO_READONLY;
    }
}
