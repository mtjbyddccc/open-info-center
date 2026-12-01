package cn.infocenter.domain.enums;

/**
 * 审核人类型。
 *
 * <p>{@link #OWNER} 是「数据 Owner」，L3 核心生产库的高危审批要求至少含 1 名 Owner
 * （见 {@code policy_approval_matrix.require_owner}）。
 */
public enum AuditorKind {

    /** 候选审核人 */
    AUDITOR("审核人"),
    /** 数据 Owner */
    OWNER("数据Owner"),
    /** 运维审核（平台级池 ds_id=0，V16：运维操作报备的审核资格） */
    OPSAUDIT("运维审核"),
    /** 口径审核（平台级池 ds_id=0，V16：指标口径交叉审核） */
    CALIBER("口径审核");

    private final String desc;

    AuditorKind(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
