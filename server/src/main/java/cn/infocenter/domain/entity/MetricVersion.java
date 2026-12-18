package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 指标版本表（{@code metric_version}）—— 口径快照，V25。
 *
 * <p>变体内 version 从 1 递增只增不减；published 版本只读，任何修改走
 * 「复制当前 active 为新草稿 → 编辑 → 发布」。
 *
 * <p><b>快照区语义（设计文档 §3）</b>：快照固化字段变更 = 升版；
 * {@code sourceTable / bizDesc / metricDesc} 三列保留在表上但已移出快照固化语义——
 * <b>读当前值</b>（原地更新不升版，版本历史/diff 不做这三列的历史对比）。
 *
 * <p>DDL 全部建 NULL（草稿允许半成品），「发布态必须非空」由服务端发布校验执行（契约 §0）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricVersion {

    /** 主键 */
    private Long id;

    /** → metric_variant.id */
    private Long variantId;

    /** 版本号，变体内从 1 递增，只增不减 */
    private Integer version;

    /** draft（可编辑）/ published（只读） */
    private String status;

    // ============ 口径快照区（版本触发字段，随版本固化） ============

    /** 计算公式【发布必填】，推 OM metricExpression.code */
    private String expression;

    /** 过滤条件（选填，升版字段） */
    private String filterCondition;

    /** 不适用场景（原「反面口径」，2026-12-17 更名；选填，升版字段） */
    private String antiCaliber;

    /** 域快照【升版字段，实施新增列】：草稿改域落本列，发布时回写 metric_master.domain（不级联） */
    private String domain;

    /** 来源表说明——已移出快照区，读当前值（迁移期冗余列） */
    private String sourceTable;

    /** 来源数据源【选填 Q6】→ ds_datasource.id，保留作二期穿透/血缘挂点 */
    private Long dsId;

    /** 存储位置（发布必填·原子） */
    private String storageLocation;

    /** 来源库名（选填） */
    private String dbName;

    /** 来源表名（发布必填·原子，自动转小写） */
    private String tableName;

    /** 聚合类型【发布必填】自主填写（不再强制 OM 枚举；枚举外值推 OM 时进 description） */
    private String aggType;

    /** 更新周期【发布必填】OM granularity 8 种之一 */
    private String updateCycle;

    /** 计量单位【发布必填】自主填写 */
    private String unit;

    /** 自定义单位（unit=Other 时必填，校验层保证） */
    private String customUnit;

    /** 依赖字段【原子发布必填】，派生/衍生恒 NULL（依赖走 metric_dependency） */
    private String depFields;

    /** 业务描述（移出快照区，读当前值） */
    private String bizDesc;

    /** 指标描述（移出快照区，读当前值） */
    private String metricDesc;

    /** 本版本变更说明（发布时必填） */
    private String changeLog;

    /** 本版本内容是否已推 OM 成功（0 未推 / 1 已推；历史事实不回置） */
    private Integer omSynced;

    /** 发布时间 */
    private LocalDateTime publishedAt;

    /** 发布人 → sys_user.id */
    private Long publishedBy;

    /** 发布来源：manual 人工 / follow 级联跟随 / rollback-cascade 级联回滚自动生成 */
    private String cascadeType;

    private Long createdBy;

    private LocalDateTime createdAt;
}
