package cn.infocenter.mapper;

import cn.infocenter.domain.entity.SecTableLevel;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code sec_table_level} 数据访问 —— 敏感表分级清单。
 *
 * <p>SQL 全部写在 {@code resources/mapper/SecTableLevelMapper.xml}（显式 SQL，可审计）。
 */
public interface SecTableLevelMapper {

    /**
     * 判定链路匹配：按 (dsId, dbName, tableName) 取生效行。
     *
     * <p>匹配顺序（模拟 {@code uk_ds_table} 语义）：优先命中
     * {@code ds_id = #{dsId}} 的行；未命中时回退 {@code ds_id IS NULL AND db_name = #{dbName}}
     * 的台账行 —— 库未纳管时台账记录也能参与判定。
     *
     * @return 生效的分级行；未配置返回 {@code null}
     */
    SecTableLevel selectActive(@Param("dsId") Long dsId,
                               @Param("dbName") String dbName,
                               @Param("tableName") String tableName);

    /**
     * 管理台分页查询（筛选条件可空，全部 AND 组合）。
     *
     * @param dsId    按数据源过滤（NULL 传 null 表示不过滤；传 -1 表示只看台账行）
     * @param level   按安全等级 L1~L4 过滤
     * @param keyword 表名 / 中文名 / 系统名模糊匹配
     */
    List<SecTableLevel> selectPage(@Param("dsId") Long dsId,
                                   @Param("level") String level,
                                   @Param("keyword") String keyword,
                                   @Param("offset") int offset,
                                   @Param("size") int size);

    long countPage(@Param("dsId") Long dsId,
                   @Param("level") String level,
                   @Param("keyword") String keyword);

    /** 按主键查询（编辑前读取） */
    SecTableLevel selectById(@Param("id") Long id);

    /** 新增 */
    int insert(SecTableLevel row);

    /** 编辑（等级 / 分项 / 描述类字段） */
    int update(SecTableLevel row);

    /** 启停（不改其它字段；已启停过则幂等） */
    int updateStatus(@Param("id") Long id,
                     @Param("status") String status,
                     @Param("updatedBy") Long updatedBy);

    /** 唯一键冲突检查（新增 / 编辑保存前） */
    SecTableLevel selectByUniqueKey(@Param("dsId") Long dsId,
                                    @Param("dbName") String dbName,
                                    @Param("tableName") String tableName);
}
