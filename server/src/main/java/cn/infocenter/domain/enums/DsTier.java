package cn.infocenter.domain.enums;

/**
 * 数据源安全分级 —— 审批判定的第一维（配合语句类别构成二维矩阵）。
 *
 * <p><b>编号方向与数据安全国标一致：数字越大，保密要求越高</b>
 * （与表级 {@link SecurityLevel} 的 L1 公开 → L4 机密 同向）。
 *
 * <ul>
 *   <li>L1 开发测试库 —— 最不敏感：普通变更可免审批，可在工作台直连执行；</li>
 *   <li>L2 一般业务库 —— 普通变更单人审批；</li>
 *   <li>L3 核心生产库 —— 最敏感：写操作必须 ≥2 人会签且须含 1 名 Owner。</li>
 * </ul>
 *
 * <p>⚠️ V13 迁移把旧口径（L1 核心生产 / L3 开发测试）整体反转过，
 * 历史审计里出现的 {@code from_value/to_value} 是<b>当时的旧编号</b>，
 * 解读旧记录时需按 V13 口径换算。
 */
public enum DsTier {

    /** 开发测试库：普通语句免审批（服务端直接执行），高危语句单人审批 */
    L1("开发测试库"),
    /** 一般业务库：普通语句单人审批，高危语句多人会签 */
    L2("一般业务库"),
    /** 核心生产库：普通语句与高危语句都需多人会签（含 1 名 Owner） */
    L3("核心生产库");

    private final String desc;

    DsTier(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /**
     * 等级序：数字越大越敏感（L1 最松 → L3 最严）。
     *
     * <p>与 {@link SecurityLevel#rank()} 同一方向，便于跨体系比较与「就高」判定。
     */
    public int rank() {
        return ordinal() + 1;
    }
}
