package cn.infocenter.domain.enums;

/**
 * 工单状态机。
 *
 * <pre>
 * DRAFT ──提交──► PENDING ──全部通过──► APPROVED ──提交人执行──► EXECUTING ──► SUCCESS / FAILED
 *                    │                                                  ▲ ▲
 *                    ├──驳回──► REJECTED（终态）                          │ │
 *                    └──取消──► CANCELED（终态）      FAILED ──重新提审──┘ └──失败重试（无需重新审批）
 * </pre>
 *
 * <p>非法流转一律拒绝并留痕（需求 §11 测试要点第 3 条）。
 */
public enum TicketStatus {

    /** 草稿 */
    DRAFT("草稿"),
    /** 待审核（会签进行中） */
    PENDING("待审核"),
    /** 审核通过，待提交人执行 */
    APPROVED("待执行"),
    /** 执行中 */
    EXECUTING("执行中"),
    /** 执行成功（终态） */
    SUCCESS("执行成功"),
    /** 执行失败（可重新提审） */
    FAILED("执行失败"),
    /** 审核驳回（终态） */
    REJECTED("已驳回"),
    /** 已取消（终态） */
    CANCELED("已取消");

    private final String desc;

    TicketStatus(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /** 是否为终态（不可再流转） */
    public boolean isTerminal() {
        return this == SUCCESS || this == REJECTED || this == CANCELED;
    }
}
