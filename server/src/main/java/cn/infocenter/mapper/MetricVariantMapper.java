package cn.infocenter.mapper;

import cn.infocenter.domain.entity.MetricVariant;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code metric_variant} 数据访问 —— 指标变体（V25）。
 *
 * <p>SQL 全部写在 {@code resources/mapper/MetricVariantMapper.xml}。
 */
public interface MetricVariantMapper {

    /** 按主键查 */
    MetricVariant selectById(@Param("id") Long id);

    /** 按 (指标, tag) 查（唯一键冲突校验） */
    MetricVariant selectByMetricTag(@Param("metricId") Long metricId, @Param("tag") String tag);

    /** 按指标英文名查（omMetricName 为 OM 幂等键，跨指标唯一性由插入校验保证） */
    MetricVariant selectByOmName(@Param("omMetricName") String omMetricName);

    /** 某指标的全部变体 */
    List<MetricVariant> selectByMetricId(@Param("metricId") Long metricId);

    /** 全部原子指标的有 active 指针的变体（依赖下拉候选 /atoms） */
    List<MetricVariant> selectAtomicVariants(@Param("tag") String tag);

    /** 某变体的全部 active 原子下游（依赖反查：dep_metric_id 指向该指标所属主表） */
    List<MetricVariant> selectByIds(@Param("ids") List<Long> ids);

    /** 新增 */
    int insert(MetricVariant row);

    /** 拨指针 + 变体状态（发布钩子用） */
    int updatePointer(@Param("id") Long id,
                      @Param("status") String status,
                      @Param("currentVersionId") Long currentVersionId);

    /** 带乐观守卫的指针回拨（级联回滚钩子）：0 行 = 指针已被并发改动（上层抛 40912） */
    int updatePointerGuarded(@Param("id") Long id,
                             @Param("status") String status,
                             @Param("currentVersionId") Long currentVersionId,
                             @Param("expectedCurrentVersionId") Long expectedCurrentVersionId);

    /** OM 同步状态回写（推送成功/失败/删除下线；沿用 gov_metric.updateSyncStatus 语义） */
    int updateSyncStatus(@Param("id") Long id,
                         @Param("syncedToOm") Integer syncedToOm,
                         @Param("omMetricId") String omMetricId,
                         @Param("omMetricFqn") String omMetricFqn,
                         @Param("lastError") String lastError);

    /** 一次指标下全部变体（联动列表 status 概要） */
    int countByMetricId(@Param("metricId") Long metricId);
}
