package cn.infocenter.security;

import cn.infocenter.domain.entity.SysRolePermission;
import cn.infocenter.mapper.SysRolePermissionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 角色 → 功能权限点的解析器（<b>以数据库为准</b>）。
 *
 * <p>演进说明：Phase 1 早期权限点是硬编码在 {@link RolePerms} 的，导致
 * {@code sys_role} 里能插入自定义角色，但算出来的权限点是空集（等于「无角色」），
 * 管理台因此无法提供「新增角色」。现在绑定关系落在 {@code sys_role_permission}，
 * 权限点<b>字典</b>仍由 {@link ClientPerms} 作为唯一真相。
 *
 * <p>三重兜底，保证「任何情况下管理员都进得去，且不会因为一张表丢了就全员失权」：
 * <ol>
 *   <li>{@code ADMIN} 角色<b>恒有全部权限点</b> —— 即使权限点行被误删；</li>
 *   <li>查库异常（表不存在 / 连不上）→ 退回 {@link RolePerms} 的代码内映射；</li>
 *   <li>查库结果为空（如迁移未跑）→ 同样退回代码内映射。</li>
 * </ol>
 *
 * <p><b>不做缓存</b>：表极小（角色数 × 权限点数），登录与续期才调用；
 * 而缓存会让「改完权限点要等一会儿才生效」变成新的坑。
 */
@Service
public class RolePermService {

    private static final Logger log = LoggerFactory.getLogger(RolePermService.class);

    private final SysRolePermissionMapper rolePermMapper;

    public RolePermService(SysRolePermissionMapper rolePermMapper) {
        this.rolePermMapper = rolePermMapper;
    }

    /**
     * 计算一组角色合并后的权限点（多个角色取并集）。
     *
     * @param roleCodes 用户持有的角色 code
     * @return 按 {@link ClientPerms#ALL} 顺序排列的权限点集合
     */
    public Set<String> permsOf(Collection<String> roleCodes) {
        List<String> codes = normalize(roleCodes);
        if (codes.isEmpty()) {
            return Set.of();
        }
        Set<String> perms = new LinkedHashSet<>(permsFromDb(codes));
        if (perms.isEmpty()) {
            // 迁移没跑 / 表被清空：退回代码内映射，避免全员失权
            perms.addAll(RolePerms.permsOf(codes));
        }
        if (codes.contains(RolePerms.ROLE_ADMIN)) {
            perms.addAll(ClientPerms.ALL);
        }
        return order(perms);
    }

    /**
     * 全部角色的权限点（管理台角色清单用）。
     *
     * @return 角色 code → 权限点列表（保持 {@link ClientPerms#ALL} 顺序）
     */
    public Map<String, List<String>> permsByRoleCode() {
        Map<String, Set<String>> grouped = new LinkedHashMap<>();
        List<SysRolePermission> rows = null;
        try {
            rows = rolePermMapper.selectAllWithRoleCode();
        } catch (RuntimeException e) {
            log.warn("读取 sys_role_permission 失败，退回代码内权限点映射：{}", e.getMessage());
        }
        if (rows != null) {
            for (SysRolePermission rp : rows) {
                if (rp.getRoleCode() == null || rp.getPermCode() == null) {
                    continue;
                }
                grouped.computeIfAbsent(rp.getRoleCode(), k -> new LinkedHashSet<>()).add(rp.getPermCode());
            }
        }
        if (grouped.isEmpty()) {
            // 兜底：至少让内置角色显示正确
            grouped.put(RolePerms.ROLE_USER, new LinkedHashSet<>(RolePerms.permsOf(List.of(RolePerms.ROLE_USER))));
            grouped.put(RolePerms.ROLE_AUDITOR,
                    new LinkedHashSet<>(RolePerms.permsOf(List.of(RolePerms.ROLE_AUDITOR))));
            grouped.put(RolePerms.ROLE_ADMIN, new LinkedHashSet<>(ClientPerms.ALL));
        }
        if (grouped.containsKey(RolePerms.ROLE_ADMIN)) {
            grouped.get(RolePerms.ROLE_ADMIN).addAll(ClientPerms.ALL);
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : grouped.entrySet()) {
            result.put(e.getKey(), List.copyOf(order(e.getValue())));
        }
        return result;
    }

    /** 单个角色的权限点 */
    public List<String> permsOfRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return List.of();
        }
        return List.copyOf(permsOf(List.of(roleCode)));
    }

    /**
     * 校验并规范化权限点：只保留字典内短码。
     *
     * @throws IllegalArgumentException 含未知短码时抛出（调用方转 42201）
     */
    public List<String> validate(List<String> perms) {
        if (perms == null || perms.isEmpty()) {
            throw new IllegalArgumentException("请至少勾选 1 个权限点");
        }
        Set<String> unknown = perms.stream()
                .filter(p -> p == null || !ClientPerms.ALL.contains(p))
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("未知权限点：" + String.join("、", unknown));
        }
        return List.copyOf(order(new LinkedHashSet<>(perms)));
    }

    // ------------------------------------------------------------------

    private List<String> permsFromDb(List<String> codes) {
        try {
            List<String> list = rolePermMapper.selectPermCodesByRoleCodes(codes);
            return list == null ? List.of() : list;
        } catch (RuntimeException e) {
            log.warn("读取角色权限点失败（roleCodes={}），退回代码内映射：{}", codes, e.getMessage());
            return List.of();
        }
    }

    /** 按字典顺序排列，过滤未知短码，保证 JWT / 前端渲染顺序稳定 */
    private static Set<String> order(Collection<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String p : ClientPerms.ALL) {
            if (raw.contains(p)) {
                out.add(p);
            }
        }
        return out;
    }

    private static List<String> normalize(Collection<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            return List.of();
        }
        return roleCodes.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
    }
}
