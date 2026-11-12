package cn.infocenter.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 角色 → 功能权限点映射（<b>代码里的唯一真相</b>）。
 *
 * <p>与 {@code doc/db_design/01-用户与权限域.md} §2 的权限矩阵、与客户端
 * {@code client/src/mock/seed.ts} 的 {@code SEED_ROLES} 三者必须一致。
 *
 * <p><b>角色可叠加</b>：一个人同时是 {@code USER} + {@code AUDITOR} 就同时有提交权和审批权
 * （但不能审批自己提交的工单 —— 由工单域的「提交人 ≠ 审批人」约束保证）。
 *
 * <p>Phase 1 不支持自定义角色权限点（权限点字典表已砍，二阶段加回
 * {@code sys_permission} + {@code sys_role_permission} 后即可扩展）。
 */
public final class RolePerms {

    private RolePerms() {
    }

    /** 内置角色 code */
    public static final String ROLE_USER = "USER";
    public static final String ROLE_AUDITOR = "AUDITOR";
    public static final String ROLE_ADMIN = "ADMIN";

    /** 角色 code → 权限点集合 */
    private static final Map<String, List<String>> BY_ROLE = Map.of(
            ROLE_USER, List.of(ClientPerms.WB, ClientPerms.EXPORT, ClientPerms.SUBMIT),
            ROLE_AUDITOR, List.of(ClientPerms.WB, ClientPerms.EXPORT, ClientPerms.SUBMIT,
                    ClientPerms.APPROVE, ClientPerms.AUDIT),
            ROLE_ADMIN, ClientPerms.ALL);

    /** 角色 code → 中文名（管理台展示用） */
    private static final Map<String, String> ROLE_NAMES = Map.of(
            ROLE_USER, "普通用户",
            ROLE_AUDITOR, "审核人",
            ROLE_ADMIN, "管理员");

    /**
     * 计算用户拥有的全部权限点（多个角色的并集）。
     *
     * @param roleCodes 用户持有的角色 code 集合
     * @return 权限点短码集合（有序）
     */
    public static Set<String> permsOf(Collection<String> roleCodes) {
        Set<String> perms = new LinkedHashSet<>();
        if (roleCodes == null) {
            return perms;
        }
        for (String code : roleCodes) {
            List<String> p = BY_ROLE.get(code);
            if (p != null) {
                perms.addAll(p);
            }
        }
        return perms;
    }

    /** 角色中文名，未知角色返回原 code */
    public static String roleName(String roleCode) {
        return ROLE_NAMES.getOrDefault(roleCode, roleCode);
    }

    /** 该角色是否被系统锁定（不可删除 / 不可改核心权限点） */
    public static boolean isSystemRole(String roleCode) {
        return BY_ROLE.containsKey(roleCode);
    }
}
