package cn.infocenter.domain.enums;

/**
 * 工单业务类型（{@code ticket.biz_type}）。
 *
 * <p>注意与 {@link AuditBizType} 区分：那是「被操作对象的类型」，
 * 这里的 {@code CHANGE}/{@code EXPORT} 是「工单自身的业务类型」。
 */
public enum TicketBizType {

    /** 变更工单 */
    CHANGE("变更工单"),
    /** 导出审批工单（复用同一套表，D10） */
    EXPORT("导出审批");

    private final String desc;

    TicketBizType(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
