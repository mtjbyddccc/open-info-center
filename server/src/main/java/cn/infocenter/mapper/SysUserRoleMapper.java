package cn.infocenter.mapper;

import cn.infocenter.domain.entity.SysRole;
import cn.infocenter.domain.entity.SysUserRole;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code sys_user_role} 数据访问。
 *
 * <p><b>权限跟随人，不跟随部门（D13）</b>：角色记录直接挂在 user_id 上，不做部门继承。
 */
public interface SysUserRoleMapper {

    /** 查询某用户持有的全部角色绑定记录 */
    List<SysUserRole> selectByUserId(@Param("userId") Long userId);

    /**
     * 查询某用户持有的全部角色（联表 {@code sys_role}）。
     *
     * <p>按绑定记录 {@code sys_user_role.id} 升序 —— 同一用户可同时持有多个角色（角色可叠加）。
     */
    List<SysRole> selectRolesByUserId(@Param("userId") Long userId);

    /** 按「用户 + 角色」查询单条绑定记录（唯一键 uk_user_role） */
    SysUserRole selectByUserAndRole(@Param("userId") Long userId, @Param("roleId") Long roleId);

    /**
     * 授予角色（Phase 1 的 source 恒为 MANUAL）。
     *
     * @return 受影响行数
     */
    int insert(SysUserRole userRole);

    /**
     * 撤销「用户 + 角色」。
     *
     * @return 受影响行数
     */
    int deleteByUserAndRole(@Param("userId") Long userId, @Param("roleId") Long roleId);
}
