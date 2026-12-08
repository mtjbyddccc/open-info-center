package cn.infocenter.domain.enums;

/**
 * 审计业务对象类型（{@code audit_change_log.biz_type}）。
 *
 * <p>见 {@code doc/db_design/05-审计域.md} §2 ③。与 {@link TicketBizType} 是两个不同字段。
 */
public enum AuditBizType {

    /** 工单 */
    TICKET("工单"),
    /** 数据源 */
    DATASOURCE("数据源"),
    /** 数据源凭证 */
    CREDENTIAL("数据源凭证"),
    /** 用户 */
    USER("用户"),
    /** 角色 */
    ROLE("角色"),
    /** 库表授权 */
    GRANT("库表授权"),
    /** 审批策略矩阵行 */
    POLICY("审批策略"),
    /** 审核人配置 */
    AUDITOR("审核人配置"),
    /** 计算参数台账（V22：口径台账 · 计算参数模块） */
    CALC_PARAM("计算参数台账");

    private final String desc;

    AuditBizType(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
