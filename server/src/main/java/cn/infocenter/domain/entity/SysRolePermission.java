package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 角色权限点（{@code sys_role_permission}）—— 「这个角色能用哪些功能」。
 *
 * <p>权限点<b>字典</b>仍在代码里（{@code ClientPerms}），本表只承载
 * 「角色 → 权限点」的绑定关系，因此 {@link #permCode} 的取值必须落在
 * {@code ClientPerms.ALL} 之内（服务端写入前校验）。
 *
 * <p>与 {@code sys_user_ds_grant} 正交：本表管「能用哪些功能」，
 * 授权表管「能碰哪些库表」，两者互不替代。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysRolePermission {

    /** 主键 */
    private Long id;

    /** 角色 id → {@code sys_role.id} */
    private Long roleId;

    /** 功能权限点短码（{@code ClientPerms}） */
    private String permCode;

    /** 授权操作人 */
    private Long createdBy;

    /** 授权时间 */
    private LocalDateTime createdAt;

    /**
     * 角色 code —— <b>非表字段</b>，仅用于联表查询时直接带回角色编码，
     * 避免上层为了按 code 分组再查一次 {@code sys_role}。
     */
    private String roleCode;
}
