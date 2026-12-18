package cn.infocenter.metric;

import java.util.List;

/**
 * 指标台账请求体（契约 {@code server/api/07-metric-registry.md} 第 1 期）。
 *
 * <p>全部为 Java record（不可变请求 DTO），照 {@code ticket/dto/TicketDtos} 风格集中在一个文件。
 */
public final class MetricDtos {
    private MetricDtos() {
    }

    /** 依赖引用（变体 id；dep_version_id 由服务端钉扎其当前 active，不收客户端值） */
    public record DepRef(Long variantId) {
    }

    /** 版本快照区字段（新建指标 / 新建变体的首版草稿内容） */
    public record VersionSnapshot(String expression,
                                  String filterCondition,
                                  String antiCaliber,
                                  String sourceTable,
                                  Long dsId,
                                  String storageLocation,
                                  String dbName,
                                  String tableName,
                                  String aggType,
                                  String updateCycle,
                                  String unit,
                                  String customUnit,
                                  String depFields,
                                  String bizDesc,
                                  String metricDesc,
                                  String changeLog) {
    }

    /** 变体信息（tag 缺省 default；omMetricName 为 OM 幂等键） */
    public record VariantSpec(String tag, String omMetricName) {
    }

    /** 新建指标（一次建三层：master + variant + version v1 草稿） */
    public record MetricCreateRequest(String metricName,
                                      String businessAbbr,
                                      String metricType,
                                      String owner,
                                      String domain,
                                      String scene,
                                      String analysisDims,
                                      VariantSpec variant,
                                      VersionSnapshot version,
                                      List<DepRef> dependencies) {
    }

    /** 更新非版本触发字段（metricName/metricType/domain 禁改，服务端拒绝） */
    public record MetricMasterUpdateRequest(String metricName,
                                            String businessAbbr,
                                            String metricType,
                                            String owner,
                                            String domain,
                                            String scene,
                                            String analysisDims) {
    }

    /**
     * 编辑草稿（快照区 + 读当前值三列 + domain 草稿位，原地保存不升版）。
     *
     * <p>{@code dependencies} 三态语义（第 2 期 §4）：
     * <ul>
     *   <li>{@code null} = 不动依赖（兼容第 1 期请求体）；</li>
     *   <li>非 null（含空数组）= 整体替换（先删后插，pin 钉各原子变体当前 active）；</li>
     *   <li>空数组对派生/衍生 = 清空依赖（草稿允许半成品，发布校验兜底 ≥1）；原子指标带非空数组 → 42201。</li>
     * </ul>
     */
    public record MetricVersionUpdateRequest(String expression,
                                             String filterCondition,
                                             String antiCaliber,
                                             String domain,
                                             String sourceTable,
                                             Long dsId,
                                             String storageLocation,
                                             String dbName,
                                             String tableName,
                                             String aggType,
                                             String updateCycle,
                                             String unit,
                                             String customUnit,
                                             String depFields,
                                             String bizDesc,
                                             String metricDesc,
                                             String changeLog,
                                             List<DepRef> dependencies) {
    }

    /** 提交发布审核（单人审核：勾 1 名口径审核池审核人） */
    public record PublishApplyRequest(Long auditorUserId) {
    }

    /** 提交回滚审核（目标必须是本变体 published 版本） */
    public record RollbackApplyRequest(Long targetVersionId, Long auditorUserId) {
    }

    /**
     * 提交废弃审核（变体级，多人会签 §4.3）：会签人 = 血缘快照全部下游 owner（系统生成，无需前端勾选）。
     * {@code retryFromTicketId} 非空 = 驳回后重发（方案 A）：新工单继承上一张被驳回工单中
     * 已通过者的 APPROVED 终态名单，仅驳回者重新投票；空 = 首次发起。
     */
    public record DeprecateApplyRequest(Long retryFromTicketId) {
    }

    /** 提交删除审核（master 软删 + 级联废弃 + OM 硬删占位；多人会签，同上） */
    public record DeleteApplyRequest(Long retryFromTicketId) {
    }
}
