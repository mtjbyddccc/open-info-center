package cn.infocenter.domain.enums;

/**
 * 数据源凭证状态。
 */
public enum CredStatus {

    /** 正常可用 */
    ACTIVE("正常"),
    /** 轮换中（宽限期，新旧口令都可用） */
    ROTATING("轮换中"),
    /** 已停用 */
    DISABLED("已停用");

    private final String desc;

    CredStatus(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
