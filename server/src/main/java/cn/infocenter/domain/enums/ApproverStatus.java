package cn.infocenter.domain.enums;

/**
 * 单个审批人的审批状态（{@code ticket_approver.status}）。
 */
public enum ApproverStatus {

    /** 待审批 */
    PENDING("待审批"),
    /** 已通过 */
    APPROVED("已通过"),
    /** 已驳回（会签终止，其余审批人转 {@link #SKIPPED}） */
    REJECTED("已驳回"),
    /** 被跳过（因他人驳回而终止，无需本人操作） */
    SKIPPED("已跳过");

    private final String desc;

    ApproverStatus(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
