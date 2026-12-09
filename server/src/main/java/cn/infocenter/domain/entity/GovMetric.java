package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/**
 * 指标口径台账（{@code gov_metric}）—— 单一可信源（SSOT），V15。
 *
 * <p>open-info-center 负责台账的增删改与审计留痕；增删改后由
 * {@code OmMetricPushService} 异步推送 OpenMetadata Metric（状态回写
 * {@link #syncedToOm}，前端展示「未同步/上传中/已同步/失败」）。
 *
 * <p>枚举字面值与 OM Metric entity 严格一致（聚合类型/计量单位/更新周期），
 * {@code unit=Other} 时 {@code customUnit} 必填（OM 服务端校验规则）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GovMetric {

    /** 主键 */
    private Long id;

    /** 指标名称（UK，中文；同步到 OM Metric.displayName） */
    private String metricName;

    /**
     * 指标英文名（V23；同步到 OM Metric.name）。
     * OM 实体名仅允许字母/数字/下划线等字符，中文名被拒（实测 400），
     * 因此 OM name 用英文名、displayName 用中文名；为空时推送失败提示补填。
     */
    private String omMetricName;

    /** 业务缩写（派生/衍生 = 维度缩写_原子指标） */
    private String businessAbbr;

    /** 指标描述（同步到 OM description） */
    private String metricDesc;

    /** 业务描述（V19，如「海运入库行为」；纯台账展示字段，不推 OM） */
    private String bizDesc;

    /** 来源库（未纳管时 NULL） */
    private Long dsId;

    /** 来源库名 */
    private String dbName;

    /** 来源表名（小写） */
    private String tableName;

    /** 存储位置（如 192.168.3.91） */
    private String storageLocation;

    /** 指标类型：atomic / derived / derivative */
    private String metricType;

    /** 聚合类型（OM MetricType 字面值，如 Sum/Average） */
    private String aggType;

    /** 计量单位（OM unitOfMeasurement 字面值；Other 时 customUnit 必填） */
    private String unit;

    /** 自定义单位（unit=Other 时必填） */
    private String customUnit;

    /** 更新周期（OM granularity 字面值，如 Day） */
    private String updateCycle;

    /** 指标状态：active / draft / deprecated */
    private String status;

    /** 责任人 */
    private String owner;

    /** 域（纯文本，本期不映射 OM Domain FQN） */
    private String domain;

    /** 适用场景 */
    private String scene;

    /** 分析维度（用户自由填写，多项逗号分隔，如「仓库,店铺」） */
    private String analysisDims;

    /** 计算公式（同步到 OM metricExpression.code） */
    private String expression;

    /** 过滤条件 */
    private String filterCondition;

    /** 指标来源表（中文名，如「理论库存表」） */
    private String sourceTable;

    /** 依赖字段（逗号分隔） */
    private String depFields;

    /** 反面口径 */
    private String antiCaliber;

    /** OM Metric FQN（= omMetricName，OM 实际 FQN 与 name 一致） */
    private String omMetricFqn;

    /** OM Metric 实体 UUID */
    private String omMetricId;

    /** 0=未同步 2=上传中 1=已同步 3=同步失败 */
    private Integer syncedToOm;

    /** 最近一次同步成功时间 */
    private LocalDateTime syncedAt;

    /** 最近一次同步失败的错误信息 */
    private String lastError;

    /** 最近更新人 */
    private Long updatedBy;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** OM 同步状态字面值 */
    public static final int SYNC_PENDING = 0;
    public static final int SYNC_PUSHING = 2;
    public static final int SYNC_OK = 1;
    public static final int SYNC_FAILED = 3;
}
