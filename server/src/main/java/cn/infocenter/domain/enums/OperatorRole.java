package cn.infocenter.domain.enums;

/**
 * 审计操作人角色快照。
 *
 * <p>{@code audit_change_log.operator_role} 记录<b>事件发生当时</b>操作人的角色，
 * 而不是查询时的实时角色 —— 人事变动后审计仍要还原「当时是谁、以什么身份操作的」。
 *
 * <p>{@link #SYSTEM} 用于服务端自发事件（定时任务、自动过期等），无对应自然人。
 *
 * <p>落库按 {@code name()}（MyBatis 全局 {@code EnumTypeHandler}），
 * 字面值须与 DDL 一致（见 {@code doc/db_design/sql/005_audit_domain.sql}）。
 */
public enum OperatorRole {

    /** 普通用户 */
    USER("普通用户"),
    /** 审核人 */
    AUDITOR("审核人"),
    /** 管理员 */
    ADMIN("管理员"),
    /** 系统（无自然人操作人） */
    SYSTEM("系统");

    private final String desc;

    OperatorRole(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /** 是否由自然人触发（{@link #SYSTEM} 返回 false） */
    public boolean isHuman() {
        return this != SYSTEM;
    }
}
