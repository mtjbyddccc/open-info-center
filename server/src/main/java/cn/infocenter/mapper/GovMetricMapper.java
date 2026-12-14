package cn.infocenter.mapper;

import cn.infocenter.domain.entity.GovMetric;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code gov_metric} 数据访问 —— 指标口径台账（V15）。
 *
 * <p>SQL 全部写在 {@code resources/mapper/GovMetricMapper.xml}（显式 SQL，可审计）。
 */
public interface GovMetricMapper {

    /** 按主键查 */
    GovMetric selectById(@Param("id") Long id);

    /** 按指标名查（唯一键冲突校验） */
    GovMetric selectByName(@Param("metricName") String metricName);

    /** 按指标英文名查（V23 UK 冲突校验；NULL 不参与唯一性） */
    GovMetric selectByOmName(@Param("omMetricName") String omMetricName);

    /** 新增 */
    int insert(GovMetric row);

    /** 编辑（全字段） */
    int update(GovMetric row);

    /** 逻辑删（status → deprecated 由服务层定；此处做硬删标记位用 deleted 语义——本表用 status 承载，物理删仅限 admin） */
    int deleteById(@Param("id") Long id);

    /** 同步状态回写（推送器专用） */
    int updateSyncStatus(@Param("id") Long id,
                         @Param("syncedToOm") int syncedToOm,
                         @Param("omMetricId") String omMetricId,
                         @Param("omMetricFqn") String omMetricFqn,
                         @Param("lastError") String lastError);

    /** 分页检索（domain/owner/status/keyword 过滤，keyword 匹配名称/缩写/描述） */
    List<GovMetric> selectPage(@Param("domain") String domain,
                               @Param("owner") String owner,
                               @Param("status") String status,
                               @Param("keyword") String keyword,
                               @Param("offset") int offset,
                               @Param("size") int size);

    long countPage(@Param("domain") String domain,
                   @Param("owner") String owner,
                   @Param("status") String status,
                   @Param("keyword") String keyword);
}
