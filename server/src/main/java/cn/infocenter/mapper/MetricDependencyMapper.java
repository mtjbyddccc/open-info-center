package cn.infocenter.mapper;

import cn.infocenter.domain.entity.MetricDependency;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code metric_dependency} 数据访问 —— 依赖钉扎（V25）。
 *
 * <p>SQL 全部写在 {@code resources/mapper/MetricDependencyMapper.xml}。
 */
public interface MetricDependencyMapper {

    /** 某版本的依赖行（派生/衍生用） */
    List<MetricDependency> selectByVersionId(@Param("metricVersionId") Long metricVersionId);

    /** 反查：钉了某原子指标（任意版本）的依赖行（下游递归遍历用） */
    List<MetricDependency> selectByDepMetricId(@Param("depMetricId") Long depMetricId);

    /** 新增 */
    int insert(MetricDependency row);

    /** 删除某版本全部依赖行（复制草稿重录 / 级联清除用） */
    int deleteByVersionId(@Param("metricVersionId") Long metricVersionId);

    /** 反查：钉了指定原子版本 id 的全部版本（级联引擎预埋） */
    List<MetricDependency> selectByDepVersionId(@Param("depVersionId") Long depVersionId);

    /** 删除指向某原子指标（任意版本）的全部依赖行（级联废弃/删除后清除引用，§4.3） */
    int deleteByDepMetricId(@Param("depMetricId") Long depMetricId);
}
