package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * OM 同步留痕（{@code metric_om_sync_log}），V25 建表、第 4 期启用。
 *
 * <p>失败重试扫描 + 对账依据（设计文档 §5.3）；第 1 期仅建表与查询能力，无写入路径。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricOmSyncLog {

    /** 主键 */
    private Long id;

    /** → metric_variant.id */
    private Long variantId;

    /** 操作：push 推送 / delete 删除 / reconcile 对账补偿 */
    private String op;

    /** 推送的目标版本 id（delete 时 NULL） */
    private Long targetVersionId;

    /** 本次操作的 omMetricName（幂等键） */
    private String omMetricName;

    /** 推送请求体（删除时 NULL） */
    private String requestBody;

    /** OM 响应摘要 */
    private String responseBody;

    /** success / failed */
    private String status;

    /** 重试次数 */
    private Integer retryCount;

    private String lastError;

    private LocalDateTime createdAt;
}
