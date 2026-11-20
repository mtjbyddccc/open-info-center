package cn.infocenter.mapper;

import cn.infocenter.domain.entity.SysRolePermission;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code sys_role_permission} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/SysRolePermissionMapper.xml}（显式 SQL，可审计）。
 *
 * <p>本表刻意不建外键：{@code sys_role} 与 {@code sys_role_permission} 的清理
 * 由服务端在同一事务内完成（先删权限点再删角色），这样审计日志能完整记录
 * 「删除了哪个角色、它原本有哪些权限点」。
 */
public interface SysRolePermissionMapper {

    /**
     * 按角色 code 批量取权限点（登录 / 续期 / 档案加载的热路径）。
     *
     * @param roleCodes 用户持有的角色 code；为空时调用方应先短路
     */
    List<String> selectPermCodesByRoleCodes(@Param("roleCodes") List<String> roleCodes);

    /** 全部「角色 → 权限点」绑定（管理台角色清单一次取全，避免 N+1） */
    List<SysRolePermission> selectAllWithRoleCode();

    /** 某角色的权限点 */
    List<String> selectPermCodesByRoleId(@Param("roleId") Long roleId);

    /** 清空某角色的权限点（改权限点 / 删角色前调用） */
    int deleteByRoleId(@Param("roleId") Long roleId);

    /**
     * 批量写入某角色的权限点。
     *
     * @param perms 权限点短码列表，调用方需保证非空且已通过字典校验
     */
    int insertBatch(@Param("roleId") Long roleId,
                    @Param("perms") List<String> perms,
                    @Param("createdBy") Long createdBy);
}
