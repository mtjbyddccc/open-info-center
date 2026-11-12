package cn.infocenter.domain.enums;

/**
 * 审计事件大类（{@code audit_change_log.category}，7 类）。
 *
 * <p>见 {@code doc/db_design/05-审计域.md} §2 ①。
 */
public enum AuditCategory {

    /** 登录会话：账号登录、登出等身份事件 */
    LOGIN("登录会话"),
    /** 工单流转：提交到执行到撤销的全过程 */
    TICKET("工单流转"),
    /** 角色权限：用户↔角色的授予与收回（功能权限） */
    PERMISSION("角色权限"),
    /** 库表授权：人 × 库 × 表 授权的新增/调整/收回（数据权限） */
    GRANT("库表授权"),
    /** 数据源配置：本体、凭证、分级、开关的变更 */
    DATASOURCE("数据源配置"),
    /** 审批策略：审批矩阵的增删改 */
    POLICY("审批策略"),
    /** 审核人配置：候选审核人池变更 */
    AUDITOR("审核人配置");

    private final String desc;

    AuditCategory(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
