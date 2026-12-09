package cn.infocenter.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 角色 → 权限点映射。
 *
 * <p>这里的断言值<b>必须</b>与客户端 {@code client/src/mock/seed.ts} 的
 * {@code SEED_ROLES} 保持一致 —— 两边不一致会导致「服务端放行但客户端不显示按钮」
 * 或反之「客户端显示按钮但服务端拒绝」。
 */
class RolePermsTest {

    @Test
    @DisplayName("USER 的权限点与客户端一致")
    void userPermsMatchClient() {
        Set<String> perms = RolePerms.permsOf(List.of("USER"));
        assertEquals(Set.of("wb", "export", "submit"), perms);
    }

    @Test
    @DisplayName("AUDITOR 的权限点与客户端一致")
    void auditorPermsMatchClient() {
        Set<String> perms = RolePerms.permsOf(List.of("AUDITOR"));
        assertEquals(Set.of("wb", "export", "submit", "approve", "audit"), perms);
    }

    @Test
    @DisplayName("ADMIN 拥有全部 13 个权限点")
    void adminHasAllPerms() {
        Set<String> perms = RolePerms.permsOf(List.of("ADMIN"));
        assertEquals(13, perms.size());
        assertEquals(Set.copyOf(ClientPerms.ALL), perms);
    }

    @Test
    @DisplayName("角色可叠加：USER + AUDITOR = 两者并集")
    void rolesAreAdditive() {
        Set<String> perms = RolePerms.permsOf(List.of("USER", "AUDITOR"));
        assertTrue(perms.contains(ClientPerms.WB));
        assertTrue(perms.contains(ClientPerms.SUBMIT));
        assertTrue(perms.contains(ClientPerms.APPROVE));
        assertTrue(perms.contains(ClientPerms.AUDIT));
        assertEquals(5, perms.size());
    }

    @Test
    @DisplayName("未知角色不带来任何权限")
    void unknownRoleGrantsNothing() {
        assertTrue(RolePerms.permsOf(List.of("DEV_SENIOR")).isEmpty());
        assertTrue(RolePerms.permsOf(null).isEmpty());
    }

    @Test
    @DisplayName("权限点短码共 13 个且互不重复")
    void permCodesAreUnique() {
        assertEquals(13, ClientPerms.ALL.size());
        assertEquals(13, Set.copyOf(ClientPerms.ALL).size());
    }
}
