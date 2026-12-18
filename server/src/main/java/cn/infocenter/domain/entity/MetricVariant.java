package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 指标变体表（{@code metric_variant}）—— 指标 + tag，V25。
 *
 * <p>一个 (指标, tag) 一行；同一指标的不同 tag 是独立版本线：各自升版、各自发布、各自回滚。
 * {@code currentVersionId} 只允许指向本变体 status=published 的版本 → 结构上保证 active 唯一。
 * OM 同步状态落本层（替代原 {@code gov_metric} 同名列），OM 只认 FQN = omMetricName 的实体。
 *
 * <p>同步状态机（沿用 gov_metric.synced_to_om 语义）：
 * {@link #SYNC_PENDING} 未同步 / {@link #SYNC_PUSHING} 上传中 / {@link #SYNC_OK} 已同步 / {@link #SYNC_FAILED} 失败。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricVariant {

    /** 0=未同步 2=上传中 1=已同步 3=同步失败（沿用 gov_metric.synced_to_om 语义） */
    public static final int SYNC_PENDING = 0;
    public static final int SYNC_OK = 1;
    public static final int SYNC_PUSHING = 2;
    public static final int SYNC_FAILED = 3;

    /** 主键 */
    private Long id;

    /** → metric_master.id */
    private Long metricId;

    /** 变体标签（UK 组成部分，创建后不可改；改 tag = 新建变体） */
    private String tag;

    /** 指标英文名（变体级必填；推 OM 的幂等键，字母开头仅字母/数字/下划线） */
    private String omMetricName;

    /** draft 草稿 / published 已发布（变体级生命周期） */
    private String status;

    /** 当前生效版本指针；active = 指针指向的 published 版本 */
    private Long currentVersionId;

    /** OM Metric 实体 UUID（推送成功后回写） */
    private String omMetricId;

    /** OM 实体 FQN（= omMetricName） */
    private String omMetricFqn;

    /** 0 未同步 / 2 上传中 / 1 已同步 / 3 失败 */
    private Integer syncedToOm;

    /** 最近一次同步成功时间 */
    private LocalDateTime syncedAt;

    /** 最近一次同步失败信息 */
    private String lastError;

    private Long createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
