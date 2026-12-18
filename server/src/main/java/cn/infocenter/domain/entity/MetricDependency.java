package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 指标依赖表（{@code metric_dependency}）—— 派生/衍生专用，V25。
 *
 * <p>仅 derived/derivative 的版本有依赖行；{@code depVersionId} 是发布时刻的审计留痕，
 * 恒等于原子当时 active 版本（不变式 §4.1），不提供改选入口。
 * {@code is_version_driver}（版本指标）概念已废除：依赖即跟随，原子升版下游无条件跟随。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricDependency {

    /** 主键 */
    private Long id;

    /** 所属派生/衍生版本 → metric_version.id */
    private Long metricVersionId;

    /** 依赖的原子指标（→ metric_master.id） */
    private Long depMetricId;

    /** 钉扎的原子版本 id，恒等于发布时刻该原子的 active */
    private Long depVersionId;

    private LocalDateTime createdAt;
}
