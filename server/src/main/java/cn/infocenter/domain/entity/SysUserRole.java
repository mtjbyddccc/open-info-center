package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.GrantSource;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 用户角色（{@code sys_user_role}）—— 角色直接配在人身上。
 *
 * <p><b>权限跟随人，不跟随部门（D13）</b>：管理员在管理台给某人配了角色，他就有该角色；
 * 把他调到别的部门，<b>角色不变、权限不变</b>，也不产生任何部门继承。
 *
 * <p>{@code source} 在 Phase 1 恒为 {@link GrantSource#MANUAL}；保留该字段是为了将来
 * 若恢复"部门级授权"（需求 FR-1.6）时无需改表加列。
 *
 * <p>员工离职时本表记录<b>保留不删</b>（账号由企微同步置 {@code status='LEFT'}），
 * 审计才能还原"他当时有哪些权限"。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysUserRole {

    /** 主键 */
    private Long id;

    /** 用户 ID（→ sys_user.id） */
    private Long userId;

    /** 角色 ID（→ sys_role.id） */
    private Long roleId;

    /** 角色来源，Phase 1 恒为 MANUAL（不继承部门） */
    private GrantSource source;

    /** 配置人（→ sys_user.id），可空 */
    private Long createdBy;

    /** 创建时间 */
    private LocalDateTime createdAt;
}
