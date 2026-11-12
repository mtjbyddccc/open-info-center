package cn.infocenter.domain.enums;

/**
 * 数据源安全分级 —— 审批判定的第一维（配合语句类别构成二维矩阵）。
 *
 * <p>L1 核心生产 · L2 一般业务 · L3 开发测试。
 */
public enum DsTier {

    /** 核心生产库：普通语句与高危语句都需多人会签（含 1 名 Owner） */
    L1("核心生产库"),
    /** 一般业务库：普通语句单人审批，高危语句多人会签 */
    L2("一般业务库"),
    /** 开发测试库：普通语句免审批（服务端直接执行），高危语句单人审批 */
    L3("开发测试库");

    private final String desc;

    DsTier(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
