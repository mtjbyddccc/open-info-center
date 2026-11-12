package cn.infocenter.domain.enums;

/**
 * 数据源启用状态。
 */
public enum DsStatus {

    /** 启用 */
    ENABLED("已启用"),
    /** 停用（不下发清单、不接受工单） */
    DISABLED("已停用");

    private final String desc;

    DsStatus(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
