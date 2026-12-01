package cn.infocenter.mapper;

import cn.infocenter.domain.entity.SysUserDsGrant;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code sys_user_ds_grant} 数据访问 —— 人 × 库 × 表授权（第一道闸门）。
 *
 * <p>授权粒度只到表级；{@code tableName='*'} 表示整库授权。
 */
public interface SysUserDsGrantMapper {

    /** 查询某用户的全部授权记录 */
    List<SysUserDsGrant> selectByUserId(@Param("userId") Long userId);

    /** 查询某用户对某个数据源的全部授权记录（含通配行 '*'） */
    List<SysUserDsGrant> selectByUserAndDs(@Param("userId") Long userId, @Param("dsId") Long dsId);

    /**
     * 查询「用户 + 数据源 + 表」的精确授权行。
     *
     * <p>注意 {@code tableName='*'} 表示整库授权；候选行 = 精确表行 + 通配行，
     * 冲突取更严者由应用层合并。
     */
    SysUserDsGrant selectByUserDsTable(@Param("userId") Long userId, @Param("dsId") Long dsId, @Param("tableName") String tableName);

    /**
     * 新增授权。
     *
     * <p>table_name 缺省 '*'、can_query / can_submit 缺省 0，由数据库默认值兜底。
     *
     * @return 受影响行数
     */
    int insert(SysUserDsGrant grant);

    /**
     * 调整授权位（can_query / can_submit）。
     *
     * <p>SQL 内置联动规则：can_submit=1 自动开 can_query；can_query=0 联动关 can_submit；
     * 两条同时命中且冲突时取更严者（deny 优先）。
     */
    int update(SysUserDsGrant grant);

    /**
     * 按主键删除授权。
     *
     * @return 受影响行数
     */
    int deleteById(@Param("id") Long id);

    /**
     * 查询某用户已授权的数据源 ID 列表。
     *
     * @param canQueryOnly true 只取 can_query=1；否则取 can_query=1 或 can_submit=1
     * @return 数据源 ID 列表（已去重）
     */
    List<Long> selectDsIdsByUser(@Param("userId") Long userId, @Param("canQueryOnly") Boolean canQueryOnly);

    /** 管理台授权清单分页（userId / dsId / keyword 姓名·登录名模糊，均可选过滤） */
    List<SysUserDsGrant> selectPage(@Param("userId") Long userId,
                                    @Param("dsId") Long dsId,
                                    @Param("keyword") String keyword,
                                    @Param("offset") int offset,
                                    @Param("size") int size);

    /** 与 {@link #selectPage} 同条件的总数 */
    long countPage(@Param("userId") Long userId, @Param("dsId") Long dsId, @Param("keyword") String keyword);
}
