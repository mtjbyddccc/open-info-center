package cn.infocenter.metric;

import cn.infocenter.config.InfocenterProperties;
import cn.infocenter.domain.entity.MetricMaster;
import cn.infocenter.domain.entity.MetricOmSyncLog;
import cn.infocenter.domain.entity.MetricVariant;
import cn.infocenter.domain.entity.MetricVersion;
import cn.infocenter.mapper.MetricMasterMapper;
import cn.infocenter.mapper.MetricOmSyncLogMapper;
import cn.infocenter.mapper.MetricVariantMapper;
import cn.infocenter.mapper.MetricVersionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 指标台账 OM 同步服务（契约 {@code server/api/07-metric-registry.md} §6 · 第 4 期）。
 *
 * <p><b>更新为主（设计文档 §5.1，2026-12-16 拍板）</b>：与旧链路
 * {@code cn.infocenter.gov.OmMetricPushService} 的「POST 创建 + 同名 409 硬删重插」不同——
 * 台账指标已在 OM 建立血缘，硬删重建会连带清血缘，级联（方案 A 全量跟随）下等于每次发布
 * 都拆重建全链路血缘。因此：
 * <ul>
 *   <li>OM 无同名实体 → {@code POST /api/v1/metrics} 创建；</li>
 *   <li>已有同名实体（按 omMetricName 回查命中）→ {@code PUT /api/v1/metrics/{id}} 更新 +
 *       description JSON PATCH 兜底（OM 服务端对已有 Metric 的 PUT 不回写 description，
 *       {@code OmMetricPushService.patchDescription} 已验证路径）；</li>
 *   <li>硬删仅保留三种场景：deprecated / 删除下线、FQN（omMetricName）变化、对账清孤儿
 *       （{@code ?hardDelete=true&recursive=true}，404 幂等视为成功）。</li>
 * </ul>
 *
 * <p><b>枚举外值推送（Q10 拍板 2026-12-17）</b>：聚合类型/计量单位已改自主填写。推送时归一
 * 大写：命中 OM 枚举 → 正常填 metricType / unitOfMeasurement；枚举外 → 不填该枚举位（留空），
 * 原值拼进 description（如「聚合类型：近 7 日移动平均」）——不拒推、不降级推假值。
 *
 * <p><b>一致性保障（设计文档 §5.3）</b>：先台账后 OM（AFTER_COMMIT 排队，OM 失败不影响台账生效）；
 * 每次动作写 {@code metric_om_sync_log} 留痕；失败置变体 {@code synced_to_om=3} +
 * {@code last_error}（手动 om-resync 对账兜底）。OM 未配置（{@code infocenter.om.*}）时
 * 全部静默跳过，台账功能不受影响。
 */
@Service
public class MetricOmSyncService {

    private static final Logger log = LoggerFactory.getLogger(MetricOmSyncService.class);

    /** OM MetricType 12 种枚举（Q10：推送值归一大写后命中才填枚举位） */
    private static final java.util.Set<String> AGG_ENUMS = java.util.Set.of(
            "AVERAGE", "COUNT", "MAX", "MEDIAN", "MIN", "MODE",
            "PERCENTAGE", "RATIO", "STANDARD_DEVIATION", "VARIANCE", "SUM", "OTHER");

    /** OM unitOfMeasurement 10 种枚举（Q10：枚举外原值进 description） */
    private static final java.util.Set<String> UNIT_ENUMS = java.util.Set.of(
            "COUNT", "DOLLARS", "EVENTS", "PERCENTAGE", "REQUESTS",
            "SIZE", "TIMESTAMP", "TRANSACTIONS", "NONE", "OTHER");

    /** OM granularity 8 种枚举（更新周期本期仍为必填枚举，不在枚举内推送抛错留痕） */
    private static final java.util.Set<String> CYCLE_ENUMS = java.util.Set.of(
            "DAY", "SECOND", "MINUTE", "HOUR", "WEEK", "MONTH", "QUARTER", "YEAR");

    /** request_body 落库截断长度（TEXT 列 65535 上限，留余量） */
    private static final int MAX_REQUEST_LOG = 60000;

    /** 留痕 op：推送（创建/更新共用） */
    public static final String OP_PUSH = "push";
    /** 留痕 op：删除 */
    public static final String OP_DELETE = "delete";
    /** 留痕 op：对账补偿（手动重推） */
    public static final String OP_RECONCILE = "reconcile";

    private final MetricMasterMapper masterMapper;
    private final MetricVariantMapper variantMapper;
    private final MetricVersionMapper versionMapper;
    private final MetricOmSyncLogMapper syncLogMapper;
    private final ObjectMapper objectMapper;

    /** OM 推送专用单线程（串行防打爆；任务内自捕获异常，沿用 gov-metric-push 模式） */
    private final ExecutorService pushExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "metric-om-push");
        t.setDaemon(true);
        return t;
    });

    /** OM 服务地址（空 = 未配置，同步禁用） */
    private final String omHost;
    /** OM Bot JWT */
    private final String omToken;
    /** 推送二级开关（host/token 之外的总闸） */
    private final boolean pushEnabled;

    public MetricOmSyncService(MetricMasterMapper masterMapper,
                               MetricVariantMapper variantMapper,
                               MetricVersionMapper versionMapper,
                               MetricOmSyncLogMapper syncLogMapper,
                               ObjectMapper objectMapper,
                               InfocenterProperties properties) {
        this.masterMapper = masterMapper;
        this.variantMapper = variantMapper;
        this.versionMapper = versionMapper;
        this.syncLogMapper = syncLogMapper;
        this.objectMapper = objectMapper;
        InfocenterProperties.Om om = properties.getOm();
        this.omHost = trimSlash(blankToNull(om.getHost()));
        this.omToken = blankToNull(om.getToken());
        this.pushEnabled = om.isPushEnabled();
        if (omHost == null || omToken == null) {
            log.info("OpenMetadata 未配置（infocenter.om.host / infocenter.om.token），指标台账 OM 同步禁用（台账功能不受影响）");
        } else if (!pushEnabled) {
            log.info("OpenMetadata 已配置但推送开关未打开（INFOCENTER_OM_PUSH_ENABLED=true 开启），指标台账 OM 同步暂缓推送");
        } else {
            log.info("指标台账 OM 同步已启用：{}", omHost);
        }
    }

    /** OM 是否已配置且允许推送（调度方据此决定是否排任务） */
    public boolean isEnabled() {
        return omHost != null && omToken != null && pushEnabled;
    }

    // ==================================================================
    // §1 调度入口（台账钩子调用；AFTER_COMMIT 排队，先台账后 OM）
    // ==================================================================

    /**
     * 事务提交后异步推送变体当前 active 内容（发布/回滚/级联钩子用）。
     * {@code oldOmMetricName} 非空且与当前不同 = omMetricName 修改场景：先硬删旧实体再推新
     * （血缘本就需重建，§5.2 末行）。
     */
    public void schedulePush(Long variantId, String oldOmMetricName) {
        if (!isEnabled()) {
            return;
        }
        submitAfterCommit(() -> {
            try {
                MetricVariant fresh = variantMapper.selectById(variantId);
                if (fresh == null || fresh.getCurrentVersionId() == null) {
                    return; // 变体已删/无 active：放弃推送
                }
                // FQN 变化：硬删旧实体（血缘重建），失败不阻断新推（重插自带的撞名兜底再试）
                if (notBlank(oldOmMetricName) && !oldOmMetricName.equals(fresh.getOmMetricName())) {
                    log.info("[OM SYNC] omMetricName 变化 {} → {}，硬删旧实体后推新",
                            oldOmMetricName, fresh.getOmMetricName());
                    try {
                        deleteFromOm(oldOmMetricName, null);
                    } catch (Exception e) {
                        log.warn("[OM SYNC] 变体 {} 旧实体 {} 删除失败，继续尝试推送：{}",
                                variantId, oldOmMetricName, e.getMessage());
                    }
                }
                pushActive(fresh, OP_PUSH);
            } catch (Exception e) {
                log.warn("[OM SYNC] 变体 {} 推送任务异常：{}", variantId, e.getMessage());
            }
        });
    }

    /**
     * 事务提交后异步从 OM 硬删（deprecated / 删除场景，§5.2）。成功 / 404 幂等后把变体
     * 同步状态置回「未同步」——废弃行恒「未同步」是预期展示（gov_metric 同款语义）。
     */
    public void scheduleDelete(Long variantId) {
        if (!isEnabled()) {
            return;
        }
        submitAfterCommit(() -> {
            MetricVariant v = null;
            try {
                v = variantMapper.selectById(variantId);
                if (v == null) {
                    return;
                }
                deleteFromOm(v.getOmMetricName(), v.getOmMetricId());
                variantMapper.updateSyncStatus(v.getId(), MetricVariant.SYNC_PENDING, null, null,
                        "已废弃/删除，OM 侧已下线");
                insertLog(v, OP_DELETE, null, null, "success", "OM 实体已下线", 0, null);
            } catch (Exception e) {
                log.warn("[OM DELETE] 变体 {} 删除任务异常：{}", variantId, e.getMessage());
                if (v != null) {
                    insertLog(v, OP_DELETE, null, null, "failed", null, 0,
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            }
        });
    }

    /** 手动重推单个变体（om-resync 对账兜底，同步调用）；返回是否推送成功 */
    public boolean resync(Long variantId) {
        MetricVariant variant = variantMapper.selectById(variantId);
        if (variant == null) {
            return false;
        }
        return pushActive(variant, OP_RECONCILE) == MetricVariant.SYNC_OK;
    }

    // ==================================================================
    // §2 推送（同步调用，供异步任务与手动重推共用）
    // ==================================================================

    /**
     * 推送变体 active 版本内容到 OM（create_or_update；结果回写变体同步状态 + 留痕）。
     * 幂等键 = omMetricName（FQN）。
     *
     * @return 终态：SYNC_OK 已同步 / SYNC_FAILED 失败 / SYNC_PENDING 未配置或无 active
     */
    public int pushActive(MetricVariant variant, String op) {
        if (!isEnabled()) {
            return MetricVariant.SYNC_PENDING;
        }
        if (variant == null || variant.getCurrentVersionId() == null) {
            return MetricVariant.SYNC_PENDING;   // 无 active 版本：无可推送内容
        }
        MetricVersion active = versionMapper.selectById(variant.getCurrentVersionId());
        MetricMaster master = active == null ? null : masterMapper.selectById(variant.getMetricId());
        if (active == null || master == null) {
            return MetricVariant.SYNC_PENDING;
        }
        markPushing(variant);
        ObjectNode body = null;
        try {
            body = buildRequest(master, variant, active);
            String omId = createOrUpdate(body);
            // 成功：回写变体同步状态 + 本版本 omSynced 置 1（历史事实，指针前移不回置）
            variantMapper.updateSyncStatus(variant.getId(), MetricVariant.SYNC_OK, omId,
                    variant.getOmMetricName(), null);
            versionMapper.markOmSynced(active.getId(), 1);
            insertLog(variant, op, active.getId(), body, "success", "id=" + omId, 0, null);
            return MetricVariant.SYNC_OK;
        } catch (Exception e) {
            log.warn("[OM PUSH FAIL] variant={} name={}: {}", variant.getId(), variant.getOmMetricName(), e.getMessage());
            String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            variantMapper.updateSyncStatus(variant.getId(), MetricVariant.SYNC_FAILED,
                    variant.getOmMetricId(), variant.getOmMetricFqn(), truncate(err, 480));
            insertLog(variant, op, active.getId(), body, "failed", null, 0, err);
            return MetricVariant.SYNC_FAILED;
        }
    }

    // ==================================================================
    // OM 调用：create_or_update / 硬删 / 按名回查 / description PATCH
    // ==================================================================

    /**
     * 推送（create_or_update 语义，§5.1 更新为主）：按 name（= omMetricName）回查——
     * 有实体 → PUT 全量更新 + description PATCH 兜底（OM 服务端对已有 Metric 的 PUT
     * 不回写 description）；无实体 → POST 创建。
     */
    private String createOrUpdate(ObjectNode body) throws Exception {
        String name = body.path("name").asText(null);
        String oldId = resolveIdByName(name);
        if (oldId != null) {
            client().put()
                    .uri(URI.create(omHost + "/api/v1/metrics/" + oldId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body.toString())
                    .retrieve().toBodilessEntity();
            patchDescription(oldId, body.path("description").asText(""));
            return oldId;
        }
        String resp = client().post()
                .uri(URI.create(omHost + "/api/v1/metrics"))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body.toString())
                .retrieve().body(String.class);
        JsonNode node = objectMapper.readTree(resp == null ? "{}" : resp);
        JsonNode idNode = node.path("id");
        if (idNode.isMissingNode() || idNode.isNull()) {
            throw new IllegalStateException("OM 响应缺 id：" + (resp == null ? "empty"
                    : resp.substring(0, Math.min(200, resp.length()))));
        }
        String omId = node.path("id").asText();
        patchDescription(omId, body.path("description").asText(""));
        return omId;
    }

    /** JSON PATCH 写 description（OM 服务端对已有 Metric 的 PUT 不回写 description 兜底） */
    private void patchDescription(String omId, String description) throws Exception {
        ObjectNode op = objectMapper.createObjectNode();
        op.put("op", "add");
        op.put("path", "/description");
        op.put("value", description);
        ArrayNode patch = objectMapper.createArrayNode();
        patch.add(op);
        client().patch()
                .uri(URI.create(omHost + "/api/v1/metrics/" + omId))
                .contentType(MediaType.parseMediaType("application/json-patch+json"))
                .body(patch.toString())
                .retrieve().toBodilessEntity();
    }

    /** OM 硬删单个实体（{@code ?hardDelete=true&recursive=true}；404 幂等；失败重试 1 次） */
    public void deleteFromOm(String omMetricName, String omMetricId) {
        String omId = notBlank(omMetricId) ? omMetricId.trim() : null;
        if (omId == null) {
            // 兜底：从未成功回写 id → 按英文名回查（与 OmMetricPushService.deleteFromOm 同款兜底）
            omId = resolveIdByName(omMetricName);
            if (omId == null) {
                return; // OM 上也无同名实体，视为已删（幂等）
            }
        }
        Exception last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                client().delete()
                        .uri(URI.create(omHost + "/api/v1/metrics/" + omId + "?hardDelete=true&recursive=true"))
                        .retrieve().toBodilessEntity();
                return;
            } catch (Exception e) {
                if (isNotFound(e)) {
                    return;   // 404 = 已不存在，幂等成功
                }
                last = e;
                if (attempt == 1) {
                    log.warn("[OM DELETE] 实体 {} 删除失败，重试一次：{}", omId, e.getMessage());
                }
            }
        }
        throw new IllegalStateException("OM 删除失败：" + (last == null ? "unknown" : last.getMessage()), last);
    }

    /** 按英文名回查 OM 实体 id（GET /api/v1/metrics/name/{fqn}）；不存在（404）返回 null */
    private String resolveIdByName(String omMetricName) {
        String name = blankToNull(omMetricName);
        if (name == null) {
            return null;
        }
        try {
            String resp = client().get()
                    .uri(URI.create(omHost + "/api/v1/metrics/name/" + name))
                    .retrieve().body(String.class);
            JsonNode idNode = objectMapper.readTree(resp == null ? "{}" : resp).path("id");
            return idNode.isMissingNode() || idNode.isNull() ? null : idNode.asText();
        } catch (Exception e) {
            if (isNotFound(e)) {
                return null;   // OM 无此实体
            }
            throw new IllegalStateException("OM 按英文名回查失败：" + e.getMessage(), e);
        }
    }

    // ==================================================================
    // 请求体构造（对齐 pusher.py / OmMetricPushService；Q10 枚举外值进描述）
    // ==================================================================

    /**
     * 构造 CreateMetricRequest 等价 JSON：name = omMetricName（OM 实体名拒收中文），
     * displayName = 指标中文名；★ Q10：aggType/unit 归一大写后命中枚举才填枚举位，
     * 枚举外不填、原值拼进 description（不拒推、不降级推假值）。
     */
    private ObjectNode buildRequest(MetricMaster master, MetricVariant variant, MetricVersion active) {
        String name = blankToNull(variant.getOmMetricName());
        if (name == null) {
            throw new IllegalStateException("变体英文名（omMetricName）为空，无法推送");
        }
        requireField(active.getExpression(), "expression（计算公式）");
        requireField(active.getUpdateCycle(), "updateCycle（更新周期）");
        String cycle = active.getUpdateCycle().trim().toUpperCase();
        if (!CYCLE_ENUMS.contains(cycle)) {
            throw new IllegalStateException("更新周期不在 OM 枚举内（8 种之一），无法推送：" + active.getUpdateCycle());
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("name", name);
        body.put("displayName", master.getMetricName().trim());
        body.put("description", buildDescription(active));
        body.put("granularity", cycle);
        // Q10 枚举外策略：命中才填枚举位；枚举外原值进 description（不拒推、不降级推假值）
        String agg = normalizeUpper(active.getAggType());
        if (agg != null && AGG_ENUMS.contains(agg)) {
            body.put("metricType", agg);
        }
        String unit = normalizeUpper(active.getUnit());
        if (unit != null && UNIT_ENUMS.contains(unit)) {
            body.put("unitOfMeasurement", unit);
        }
        if ("OTHER".equals(agg) && notBlank(active.getCustomUnit())) {
            body.put("customUnitOfMeasurement", active.getCustomUnit().trim());
        }
        ObjectNode expr = body.putObject("metricExpression");
        expr.put("language", "SQL");
        expr.put("code", active.getExpression() == null ? null : active.getExpression().trim());
        return body;
    }

    /**
     * 拼 OM description 富文本（对齐 {@code OmMetricPushService.buildDescription}）：
     * 公式不进来（走 metricExpression.code）；★ Q10：枚举外的聚合类型/计量单位原值拼入
     * （命中枚举的不重复拼）。
     */
    private String buildDescription(MetricVersion active) {
        StringBuilder sb = new StringBuilder();
        sb.append("【指标描述】\n").append(active.getMetricDesc() == null ? "（无）" : active.getMetricDesc());
        appendLine(sb, "业务描述", active.getBizDesc());
        appendLine(sb, "过滤条件", active.getFilterCondition());
        appendLine(sb, "依赖字段", active.getDepFields());
        appendLine(sb, "不适用场景", active.getAntiCaliber());
        String agg = normalizeUpper(active.getAggType());
        if (notBlank(agg) && !AGG_ENUMS.contains(agg)) {
            appendLine(sb, "聚合类型", active.getAggType());
        }
        String unit = normalizeUpper(active.getUnit());
        if (notBlank(unit) && !UNIT_ENUMS.contains(unit)) {
            appendLine(sb, "计量单位", active.getUnit());
        }
        return sb.toString();
    }

    /** 追加一段「【标签】值」，值为空时跳过（description 不输出空段） */
    private static void appendLine(StringBuilder sb, String label, String value) {
        String v = blankToNull(value);
        if (v != null) {
            sb.append("\n\n【").append(label).append("】").append(v);
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** OM REST 客户端（Bot JWT 鉴权；每次构建，与 OmMetricPushService 同款） */
    private RestClient client() {
        return RestClient.builder()
                .defaultHeader("Authorization", "Bearer " + omToken)
                .build();
    }

    /** 聚合类型/单位归一大写：去空白转大写；「Standard Deviation」带空格写法归一为 STANDARD_DEVIATION */
    private static String normalizeUpper(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.trim().replaceAll("\\s+", "_").toUpperCase();
        return "STANDARD_DEVIATION".equals(s) ? "STANDARD_DEVIATION" : s;
    }

    /** 事务提交后排队执行（无活动事务时立即异步，沿用 GovMetricService 同款模式） */
    private void submitAfterCommit(Runnable task) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            pushExecutor.submit(task);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                pushExecutor.submit(task);
            }
        });
    }

    /** 写同步留痕（失败不影响同步主链路） */
    private void insertLog(MetricVariant variant, String op, Long targetVersionId, ObjectNode body,
                           String status, String responseSummary, int retryCount, String lastError) {
        try {
            syncLogMapper.insert(MetricOmSyncLog.builder()
                    .variantId(variant.getId())
                    .op(op)
                    .targetVersionId(targetVersionId)
                    .omMetricName(variant.getOmMetricName() == null ? "" : variant.getOmMetricName())
                    .requestBody(body == null ? null : truncate(body.toString(), MAX_REQUEST_LOG))
                    .responseBody(truncate(responseSummary, 2000))
                    .status(status)
                    .retryCount(retryCount)
                    .lastError(truncate(lastError, 500))
                    .build());
        } catch (Exception e) {
            log.warn("[OM SYNC] 留痕写入失败（不影响主链路）：{}", e.getMessage());
        }
    }

    /** 置「上传中」（前端立即看到状态变化；异常不外抛） */
    private void markPushing(MetricVariant variant) {
        try {
            variantMapper.updateSyncStatus(variant.getId(), MetricVariant.SYNC_PUSHING,
                    variant.getOmMetricId(), variant.getOmMetricFqn(), null);
        } catch (Exception e) {
            log.warn("[OM SYNC] 置上传中状态失败（不影响主链路）：{}", e.getMessage());
        }
    }

    private static boolean isNotFound(Exception e) {
        if (e instanceof RestClientResponseException re) {
            return re.getStatusCode().value() == 404;
        }
        return e.getMessage() != null && e.getMessage().contains("404");
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String trimSlash(String s) {
        if (s == null) {
            return null;
        }
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }

    private static String requireField(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("推送所需字段为空：" + field);
        }
        return v.trim();
    }
}
