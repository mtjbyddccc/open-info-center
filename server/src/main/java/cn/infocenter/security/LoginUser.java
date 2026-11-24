package cn.infocenter.security;

import java.util.List;

/**
 * 已认证的登录用户（服务端侧上下文）。
 *
 * <p>字段与客户端 {@code CurrentUser} 对齐，但服务端额外携带
 * {@link #perms()}（功能权限点）与 {@link #roles()}（角色 code 列表），
 * 供 {@code @RequiresPerm} 切面做逐接口校验。
 *
 * @param userId        {@code sys_user.id}
 * @param wecomUserid   企微 UserID（客户端的 {@code key}）
 * @param name          姓名（客户端的 {@code name}）
 * @param deptName      部门（客户端的 {@code dept}）
 * @param centerName    所属中心名（映射旧列 {@code center_name}；敏感表跨中心判定用）
 * @param roles         角色 code 列表（可叠加）
 * @param perms         功能权限点短码列表
 * @param clientVersion 客户端版本（用于版本强控）
 */
public record LoginUser(
        Long userId,
        String wecomUserid,
        String name,
        String deptName,
        String centerName,
        List<String> roles,
        List<String> perms,
        String clientVersion) {

    /** 是否持有指定权限点 */
    public boolean hasPerm(String perm) {
        return perms != null && perms.contains(perm);
    }

    /** 是否是管理员 */
    public boolean isAdmin() {
        return roles != null && roles.contains(RolePerms.ROLE_ADMIN);
    }

    /** 兼容旧签名的便捷构造（centerName 未知时用） */
    public static LoginUser of(Long userId, String wecomUserid, String name, String deptName,
                               List<String> roles, List<String> perms, String clientVersion) {
        return new LoginUser(userId, wecomUserid, name, deptName, null, roles, perms, clientVersion);
    }
}
