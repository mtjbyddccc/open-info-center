package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/**
 * 计算参数台账（{@code gov_calc_param}）—— 口径台账第二个模块，V22。
 *
 * <p>与指标口径台账（{@link GovMetric}）<b>相互独立</b>：不做 metric_id 从属、
 * 不做级联删除、不推 OpenMetadata。字段分组与 gov_metric 同构（定位/归属/存储/定义），
 * 差异是无 OM 同步组字段，且 {@code title}（标题）置定位组首位。
 *
 * <p>写操作（新增/修改/删除）与指标口径同构：一律建 {@code biz_type='CALC_PARAM'}
 * 审核工单交叉审核（审核人复用平台级口径审核池），会签全通过后由
 * {@code GovCalcParamService#applyApprovedTicket} 自动落库 + 留审计。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GovCalcParam {

    /** 主键 */
    private Long id;

    /** 标题（一句话概括，如 修改系数/修改公式/简述） */
    private String title;

    /** 参数名（UK） */
    private String paramName;

    /** 核心业务场景（如 订单下载） */
    private String bizScene;

    /** 业务描述（整体公式场景描述） */
    private String bizDesc;

    /** 需求方（部门或个人） */
    private String requester;

    /** 责任人（姓名/工号，邮件源头） */
    private String owner;

    /** 执行人（姓名/工号，公式修改人） */
    private String executor;

    /** 数据源（可空 = 未纳管） */
    private Long dsId;

    /** 存储位置（如 192.168.3.91） */
    private String storageLocation;

    /** 库名（如 dwd） */
    private String dbName;

    /** 来源表名（小写） */
    private String tableName;

    /** 参数字段（修改参数的字段） */
    private String paramField;

    /** 公式（计算公式） */
    private String formula;

    /** 最近更新人 */
    private Long updatedBy;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
