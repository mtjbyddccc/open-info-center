package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.RoleType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 角色（{@code sys_role}）—— 决定"能用哪些功能"，与"能碰哪些数据"正交。
 *
 * <p>角色 = <b>功能身份</b>。功能层（角色）管"能用哪些功能"，数据层（{@code sys_user_ds_grant}）
 * 管"能碰哪些库哪些表"，两层互不替代：有提交工单的功能但表没授权，照样提不了单。
 *
 * <p><b>角色可叠加</b>：一个人同时持有 {@code USER} + {@code AUDITOR} 就有提交权和审批权
 * （但不能审批自己提交的工单）。
 *
 * <p><b>Phase 1 没有权限点字典表</b>（D15 瘦身）：功能权限按 {@code roleCode} 在代码里枚举，
 * 库中的 {@code roleCode} 取值就是那份枚举的唯一真相来源（USER / AUDITOR / ADMIN）。
 *
 * <p>{@code isLocked=true} 表示系统角色，不可删除。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysRole {

    /** 主键 */
    private Long id;

    /** 角色编码（唯一）：USER/AUDITOR/ADMIN/自定义 —— 功能权限枚举的契约键 */
    private String roleCode;

    /** 显示名 */
    private String roleName;

    /** 角色类型：SYSTEM=内置角色，CUSTOM=自定义角色 */
    private RoleType roleType;

    /** 是否锁定：true=系统角色，不可删除 */
    private Boolean isLocked;

    /** 角色说明 */
    private String description;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}
