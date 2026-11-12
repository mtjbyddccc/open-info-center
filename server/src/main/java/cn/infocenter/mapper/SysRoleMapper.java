package cn.infocenter.mapper;

import cn.infocenter.domain.entity.SysRole;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code sys_role} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/SysRoleMapper.xml}（显式 SQL，可审计）。
 */
public interface SysRoleMapper {

    /** 按主键查询 */
    SysRole selectById(@Param("id") Long id);

    /** 按角色编码查询（role_code 唯一，功能权限枚举的契约键） */
    SysRole selectByCode(@Param("roleCode") String roleCode);

    /** 查询全部角色（管理台列表用） */
    List<SysRole> selectAll();

    /**
     * 新增角色。
     *
     * <p>role_type 缺省 CUSTOM、is_locked 缺省 0，由数据库默认值兜底。
     *
     * @return 受影响行数
     */
    int insert(SysRole role);

    /**
     * 更新角色（显示名 / 说明 / 锁定标记）。
     *
     * <p>只更新非 null 字段；三个字段全为 null 时不做任何变更。
     */
    int update(SysRole role);

    /**
     * 删除角色 —— 系统角色（is_locked=1）不可删除。
     *
     * @return 受影响行数；命中系统角色时返回 0
     */
    int deleteById(@Param("id") Long id);
}
