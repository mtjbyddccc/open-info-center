package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 指标主表（{@code metric_master}）—— 身份层，V25。
 *
 * <p>一个指标一行，字段跨版本/跨变体不变；{@code metricName/metricType}
 * 创建后不可改（改名/换类型 = 新建，服务端拒绝 UPDATE）。
 * 四层模型：master → variant → version → dependency（设计文档 §2.1）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricMaster {

    /** 主键 */
    private Long id;

    /** 指标名称（UK，中文；创建后不可改，改名 = 新建） */
    private String metricName;

    /** 业务缩写（选填） */
    private String businessAbbr;

    /** 指标类型：atomic 原子 / derived 派生 / derivative 衍生（创建后不可改） */
    private String metricType;

    /** 责任人（必填，非版本触发） */
    private String owner;

    /** 域（必填；⚠️ 升版字段：改域走草稿→发布链路，发布时回写本列，不级联） */
    private String domain;

    /** 适用场景（必填，非版本触发） */
    private String scene;

    /** 分析维度（选填，多项逗号分隔） */
    private String analysisDims;

    /** 创建人 → sys_user.id */
    private Long createdBy;

    private LocalDateTime createdAt;

    /** 最近更新人 → sys_user.id */
    private Long updatedBy;

    private LocalDateTime updatedAt;

    /** 软删标记（0 在用 / 1 已删），删除变体全部时置 1 */
    private Integer deleted;
}
