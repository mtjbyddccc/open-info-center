package cn.infocenter.domain.enums;

/**
 * 语句类别 —— 审批判定的第二维。
 *
 * <p>与 {@link DsTier} 组成二维矩阵（{@code policy_approval_matrix}）。
 * 取值由服务端判定内核产出（重做解析，不信任客户端结论）。
 */
public enum StmtClass {

    /** 只读语句：不审批、不进工单 */
    READ_ONLY("只读语句"),
    /** 普通语句 */
    NORMAL("普通语句"),
    /** 高危语句 */
    HIGH_RISK("高危语句");

    private final String desc;

    StmtClass(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
