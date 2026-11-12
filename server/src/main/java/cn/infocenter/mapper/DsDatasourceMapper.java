package cn.infocenter.mapper;

import cn.infocenter.domain.entity.DsDatasource;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code ds_datasource} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/DsDatasourceMapper.xml}（显式 SQL，可审计）。
 *
 * <p><b>软删除口径</b>：{@code deleted_at} 非空即已软删除。
 * 列表类查询（{@link #selectAll} / {@link #selectByIds} / {@link #selectEnabledByIds}）只取未删除行；
 * 单条查询（{@link #selectById} / {@link #selectByCode}）不做过滤，便于唯一性校验与后台追溯。
 */
public interface DsDatasourceMapper {

    /** 按主键查询 */
    DsDatasource selectById(@Param("id") Long id);

    /** 按业务编码查询（唯一键 uk_ds_code） */
    DsDatasource selectByCode(@Param("dsCode") String dsCode);

    /** 查询全部未软删的数据源（管理台列表用） */
    List<DsDatasource> selectAll();

    /** 按主键批量查询未软删的数据源（ids 为空时返回空列表） */
    List<DsDatasource> selectByIds(@Param("ids") List<Long> ids);

    /** 按主键批量查询未软删且状态为 ENABLED 的数据源（ids 为空时返回空列表） */
    List<DsDatasource> selectEnabledByIds(@Param("ids") List<Long> ids);

    /**
     * 新增数据源。
     *
     * @return 受影响行数
     */
    int insert(@Param("ds") DsDatasource ds);

    /**
     * 更新数据源（按主键，动态更新非空字段）。
     *
     * <p>注意：{@code tier} 变更须由上层额外写审计日志，L1↔L3 跨级变更属敏感操作。
     */
    int update(@Param("ds") DsDatasource ds);

    /**
     * 软删除：置 {@code deleted_at}、记录操作人，并把状态一并置为 {@code DISABLED}。
     *
     * @param updatedBy 操作人（→ sys_user.id）
     * @return 受影响行数
     */
    int softDelete(@Param("id") Long id, @Param("updatedBy") Long updatedBy);
}
