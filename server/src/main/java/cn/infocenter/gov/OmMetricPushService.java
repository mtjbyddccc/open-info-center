package cn.infocenter.gov;

import cn.infocenter.config.InfocenterProperties;
import cn.infocenter.domain.entity.GovMetric;
import cn.infocenter.mapper.GovMetricMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.URI;

/**
 * OpenMetadata Metric 推送器（需求 11 · 口径审计，V15；2026-12-09 起正式启用）。
 *
 * <p><b>字段映射严格对齐</b> {@code om_metrics/fds/pusher.py}（Python SDK 版）：
 * <ul>
 *   <li>{@code POST {host}/api/v1/metrics}（create_or_update 语义，Bot JWT 鉴权）；</li>
 *   <li>granularity / metricType / unitOfMeasurement 转 UPPERCASE enum；</li>
 *   <li>{@code metricExpression = {language: "SQL", code: expression}}（空则 code=null，不编造）；</li>
 *   <li>★ description PATCH 兜底：OM 服务端对已有 Metric 的 PUT 更新不回写 description，
 *       必须用 {@code PATCH .../api/v1/metrics/{id}}（Content-Type: application/json-patch+json）单独写；</li>
 *   <li>删除 = {@code DELETE .../api/v1/metrics/{id}?hardDelete=true&recursive=true}（404 幂等视为成功）。</li>
 * </ul>
 *
 * <p><b>映射约定（2026-12-09 拍板）</b>：
 * <ul>
 *   <li>OM name/FQN = {@code metric_name} 原文（中文直接推，不带域前缀）；</li>
 *   <li>description 拼富口径文本（指标描述/业务描述/过滤条件/依赖字段/反面口径），
 *       公式不进 description（走 metricExpression.code）；</li>
 *   <li>draft 不推 OM（{@code synced_to_om} 恒「未同步」），deprecated 下线时 OM 硬删，
 *       由 {@code GovMetricService} 决策、本服务只负责单条推送/删除。</li>
 * </ul>
 *
 * <p>OM 地址与 Bot Token 走配置 {@code infocenter.om.*}（环境变量
 * {@code INFOCENTER_OM_HOST} / {@code INFOCENTER_OM_TOKEN} / {@code INFOCENTER_OM_PUSH_ENABLED}）；
 * host 未配置或 push-enabled=false 时推送静默跳过（状态恒「未同步」，不影响台账功能）。
 */
@Service
public class OmMetricPushService {

    private static final Logger log = LoggerFactory.getLogger(OmMetricPushService.class);

    private final GovMetricMapper govMetricMapper;
    private final ObjectMapper objectMapper;

    /** OM 服务地址（空 = 未配置，推送禁用） */
    private final String omHost;
    /** OM Bot JWT */
    private final String omToken;
    /** 推送二级开关（host/token 之外的总闸） */
    private final boolean pushEnabled;

    public OmMetricPushService(GovMetricMapper govMetricMapper,
                               ObjectMapper objectMapper,
                               InfocenterProperties properties) {
        this.govMetricMapper = govMetricMapper;
        this.objectMapper = objectMapper;
        InfocenterProperties.Om om = properties.getOm();
        this.omHost = trimSlash(blankToNull(om.getHost()));
        this.omToken = blankToNull(om.getToken());
        this.pushEnabled = om.isPushEnabled();
        if (omHost == null || omToken == null) {
            log.info("OpenMetadata 未配置（infocenter.om.host / infocenter.om.token），指标口径同步禁用（台账功能不受影响）");
        } else if (!pushEnabled) {
            log.info("OpenMetadata 已配置但推送开关未打开（INFOCENTER_OM_PUSH_ENABLED=true 开启），指标口径同步暂缓推送");
        } else {
            log.info("OpenMetadata 指标同步已启用：{}", omHost);
        }
    }

    /** OM 是否已配置且允许推送（台账接口据此决定写完后的推送行为） */
    public boolean isEnabled() {
        return omHost != null && omToken != null && pushEnabled;
    }

    // ==================================================================
    // §1 推送单条（create_or_update）
    // ==================================================================

    /**
     * 推送一条指标到 OM（同步调用，供异步任务与手动重推共用）。
     * 推送结果回写 {@code gov_metric.synced_to_om / om_metric_id / last_error}。
     *
     * @return 终态：1 已同步 / 3 失败
     */
    public int push(GovMetric m) {
        if (!isEnabled()) {
            return GovMetric.SYNC_PENDING;
        }
        // 置「上传中」让前端立即看到状态变化
        govMetricMapper.updateSyncStatus(m.getId(), GovMetric.SYNC_PUSHING, m.getOmMetricId(), m.getOmMetricFqn(), null);
        try {
            String omId = createOrUpdate(m);
            if (omId != null && !omId.isBlank()) {
                // ★ FQN = om_metric_name（OM 实际 FQN 与 name 一致；V23 起不再拼域前缀）
                govMetricMapper.updateSyncStatus(m.getId(), GovMetric.SYNC_OK, omId,
                        m.getOmMetricName(), null);
                return GovMetric.SYNC_OK;
            }
            govMetricMapper.updateSyncStatus(m.getId(), GovMetric.SYNC_FAILED, m.getOmMetricId(), m.getOmMetricFqn(),
                    "OM 未返回实体 id");
            return GovMetric.SYNC_FAILED;
        } catch (Exception e) {
            log.warn("[OM PUSH FAIL] id={} name={}: {}", m.getId(), m.getMetricName(), e.getMessage());
            String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            govMetricMapper.updateSyncStatus(m.getId(), GovMetric.SYNC_FAILED, m.getOmMetricId(), m.getOmMetricFqn(),
                    err.length() > 480 ? err.substring(0, 480) : err);
            return GovMetric.SYNC_FAILED;
        }
    }

    /** create_or_update：POST /api/v1/metrics；成功返回 OM UUID */
    private String createOrUpdate(GovMetric m) throws Exception {
        ObjectNode body = buildRequest(m);
        String resp = client().post()
                .uri(URI.create(omHost + "/api/v1/metrics"))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body.toString())
                .retrieve()
                .body(String.class);
        JsonNode node = objectMapper.readTree(resp == null ? "{}" : resp);
        JsonNode idNode = node.path("id");
        if (idNode.isMissingNode() || idNode.isNull()) {
            throw new IllegalStateException("OM 响应缺 id：" + (resp == null ? "empty" : resp.substring(0, Math.min(200, resp.length()))));
        }
        String omId = idNode.asText();
        // ★ description PATCH 兜底（pusher.py 同款）：PUT 更新已有 Metric 时 description 被忽略
        patchDescription(omId, buildDescription(m));
        return omId;
    }

    /**
     * 构造 CreateMetricRequest 等价 JSON（对齐 pusher.py _build_request）。
     *
     * <p>name = {@code om_metric_name}（指标英文名，V23 新增字段）——OM 实体名拒收中文
     * （真环境实测 400 Invalid request format，与参考项目全用英文短码的原因一致）；
     * displayName = {@code metric_name}（中文名）。
     */
    private ObjectNode buildRequest(GovMetric m) {
        String name = blankToNull(m.getOmMetricName());
        if (name == null) {
            // 前端会原样透出 last_error —— 文案里直接给出「补填后重推」的出路
            throw new IllegalStateException("指标英文名为空（推送 OpenMetadata 必填），请补填指标英文名后重推");
        }
        requireField(m.getMetricName(), "metric_name");
        requireField(m.getUpdateCycle(), "update_cycle");
        requireField(m.getAggType(), "agg_type");
        requireField(m.getUnit(), "unit");

        ObjectNode body = objectMapper.createObjectNode();
        body.put("name", name);
        body.put("displayName", m.getMetricName().trim());
        body.put("description", buildDescription(m));
        body.put("granularity", m.getUpdateCycle().trim().toUpperCase());           // Day → DAY
        body.put("metricType", normalizeAgg(m.getAggType()));                        // Sum → SUM
        body.put("unitOfMeasurement", m.getUnit().trim().toUpperCase());             // Count → COUNT
        if ("OTHER".equalsIgnoreCase(m.getUnit().trim())) {
            body.put("customUnitOfMeasurement",
                    requireField(m.getCustomUnit(), "custom_unit（unit=Other 时必填）"));
        }
        ObjectNode expr = body.putObject("metricExpression");
        expr.put("language", "SQL");
        expr.put("code", m.getExpression() == null ? null : m.getExpression().trim());
        // style 不推（OM 可选）；owner/domain/tags 本期不推（域是纯文本，非 OM FQN）
        return body;
    }

    /**
     * 拼 OM 侧 description 富文本（拍板 ③）——仅有值的段才输出。
     * 公式不进来（走 metricExpression.code）；存储位置/库表等来源信息不拼
     * （OM 侧血缘二期再做，现在拼进去是噪音）。
     *
     * <p>推送给 {@code create_or_update} 的 body 与 PATCH 兜底共用本方法，
     * 保证两处内容一致。
     */
    private String buildDescription(GovMetric m) {
        StringBuilder sb = new StringBuilder();
        String desc = blankToNull(m.getMetricDesc());
        sb.append("【指标描述】\n").append(desc == null ? "（无）" : desc);

        appendLine(sb, "业务描述", m.getBizDesc());
        appendLine(sb, "过滤条件", m.getFilterCondition());
        appendLine(sb, "依赖字段", m.getDepFields());
        appendLine(sb, "反面口径", m.getAntiCaliber());
        return sb.toString();
    }

    /** 追加一段「【标签】值」，值为空时跳过（description 不输出空段） */
    private static void appendLine(StringBuilder sb, String label, String value) {
        String v = blankToNull(value);
        if (v != null) {
            sb.append("\n\n【").append(label).append("】").append(v);
        }
    }

    // ==================================================================
    // §2 删除
    // ==================================================================

    /** OM 侧硬删（对应 pusher.py clean_metric：已不存在视为成功） */
    public boolean deleteFromOm(GovMetric m) {
        if (!isEnabled()) {
            return false;
        }
        String omId = m.getOmMetricId();
        if (omId == null || omId.isBlank()) {
            return true; // 本就没推上去，视为已删
        }
        try {
            client().delete()
                    .uri(URI.create(omHost + "/api/v1/metrics/" + omId + "?hardDelete=true&recursive=true"))
                    .retrieve().toBodilessEntity();
            return true;
        } catch (Exception e) {
            // 404 = OM 上已无该实体，按成功处理（幂等）
            if (e.getMessage() != null && e.getMessage().contains("404")) {
                return true;
            }
            throw new IllegalStateException("OM 删除失败：" + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** JSON PATCH 写 description（pusher.py 的 PUT 不回写 description 兜底） */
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

    private RestClient client() {
        return RestClient.builder()
                .defaultHeader("Authorization", "Bearer " + omToken)
                .build();
    }

    private static String requireField(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("推送所需字段为空：" + field);
        }
        return v.trim();
    }

    /** 聚合类型归一：容忍小写输入与「Standard Deviation」带空格写法 */
    private static String normalizeAgg(String v) {
        String s = v.trim().replaceAll("\\s+", "").toUpperCase();
        return switch (s) {
            case "STANDARDDEVIATION" -> "STANDARD_DEVIATION";
            default -> s;
        };
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String trimSlash(String s) {
        if (s == null) {
            return null;
        }
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
