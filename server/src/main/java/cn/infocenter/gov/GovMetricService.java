package cn.infocenter.gov;

import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.GovMetric;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.GovMetricMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.LoginUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 指标口径台账服务（需求 11 · 口径审计，V15）。
 *
 * <p><b>一条线语义</b>（用户拍板口径）：
 * <ol>
 *   <li>同事务：写 {@code gov_metric} + 写 {@code audit_change_log}（字段级前后值）——权威留痕，永不因 OM 失败回滚；</li>
 *   <li>事务提交后（AFTER_COMMIT）：单线程异步推送 OM（create_or_update Metric），结果回写 synced_to_om；</li>
 *   <li>前端列表「同步状态」列轮询展示：未同步(0) / 上传中(2) / 已同步(1) / 失败(3，可重推)。</li>
 * </ol>
 *
 * <p>OM 未配置（INFOCENTER_OM_HOST/TOKEN 缺失）时推送静默跳过——台账功能独立可用。
 */
@Service
public class GovMetricService {

    private static final Logger log = LoggerFactory.getLogger(GovMetricService.class);

    private static final Set<String> METRIC_TYPES = Set.of("atomic", "derived", "derivative");
    private static final Set<String> AGG_TYPES = Set.of("Average", "Count", "Max", "Median", "Min", "Mode",
            "Other", "Percentage", "Ratio", "StandardDeviation", "Variance", "Sum");
    private static final Set<String> UNITS = Set.of("Count", "Dollars", "Events", "Percentage", "Requests",
            "Size", "Timestamp", "Transactions", "None", "Other");
    private static final Set<String> CYCLES = Set.of("Day", "Second", "Minute", "Hour", "Week", "Month", "Quarter", "Year");
    private static final Set<String> STATUSES = Set.of("active", "draft", "deprecated");

    private final GovMetricMapper govMetricMapper;
    private final DsDatasourceMapper dsMapper;
    private final AuditService auditService;
    private final OmMetricPushService pushService;
    private final ObjectMapper objectMapper;

    /** OM 推送专用单线程（串行防打爆；任务内自捕获异常） */
    private final ExecutorService pushExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "om-metric-push");
        t.setDaemon(true);
        return t;
    });

    public GovMetricService(GovMetricMapper govMetricMapper,
                            DsDatasourceMapper dsMapper,
                            AuditService auditService,
                            OmMetricPushService pushService,
                            ObjectMapper objectMapper) {
        this.govMetricMapper = govMetricMapper;
        this.dsMapper = dsMapper;
        this.auditService = auditService;
        this.pushService = pushService;
        this.objectMapper = objectMapper;
    }

    // ==================================================================
    // §1 检索
    // ==================================================================

    public PageResult<GovMetric> list(String domain, String owner, String status, String keyword,
                                      int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<GovMetric> rows = govMetricMapper.selectPage(blankToNull(domain), blankToNull(owner),
                blankToNull(status), blankToNull(keyword), (p - 1) * s, s);
        long total = govMetricMapper.countPage(blankToNull(domain), blankToNull(owner), blankToNull(status), blankToNull(keyword));
        return PageResult.of(rows, total, p, s);
    }

    public GovMetric detail(Long id) {
        return requireRow(id);
    }

    // ==================================================================
    // §2 增 / 改 / 删（同事务留审计 + AFTER_COMMIT 异步推 OM）
    // ==================================================================

    @Transactional
    public GovMetric create(LoginUser me, GovMetric req) {
        validate(req, null);
        if (govMetricMapper.selectByName(req.getMetricName().trim()) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标已存在：" + req.getMetricName().trim());
        }
        GovMetric row = new GovMetric(
                null,
                req.getMetricName().trim(), req.getBusinessAbbr(), req.getMetricDesc(),
                req.getDsId(), req.getDbName(), req.getTableName() == null ? null : req.getTableName().trim().toLowerCase(),
                req.getStorageLocation(),
                req.getMetricType(), req.getAggType(), req.getUnit(), req.getCustomUnit(),
                req.getUpdateCycle(), req.getStatus(),
                req.getOwner(), req.getDomain(), req.getScene(), req.getAnalysisDims(),
                req.getExpression(), req.getFilterCondition(), req.getSourceTable(),
                req.getDepFields(), req.getAntiCaliber(),
                null, null, GovMetric.SYNC_PENDING, null, null,
                me.userId(), null, null);
        govMetricMapper.insert(row);

        auditService.recordConfig(cn.infocenter.domain.enums.AuditCategory.DATASOURCE,
                "METRIC_CREATE", cn.infocenter.domain.enums.AuditBizType.DATASOURCE,
                row.getId(), row.getMetricName(), row.getDsId(), null,
                null, row.getStatus(), null, toJson(extraOf(row)), me);

        // 事务提交后异步推 OM（失败不影响台账）
        schedulePush(row.getId());
        return govMetricMapper.selectById(row.getId());
    }

    @Transactional
    public GovMetric update(LoginUser me, Long id, GovMetric req) {
        GovMetric before = requireRow(id);
        validate(req, id);
        if (govMetricMapper.selectByName(req.getMetricName().trim()) != null
                && !govMetricMapper.selectByName(req.getMetricName().trim()).getId().equals(id)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标已存在：" + req.getMetricName().trim());
        }
        GovMetric row = new GovMetric(
                id,
                req.getMetricName().trim(), req.getBusinessAbbr(), req.getMetricDesc(),
                req.getDsId(), req.getDbName(), req.getTableName() == null ? null : req.getTableName().trim().toLowerCase(),
                req.getStorageLocation(),
                req.getMetricType(), req.getAggType(), req.getUnit(), req.getCustomUnit(),
                req.getUpdateCycle(), req.getStatus(),
                req.getOwner(), req.getDomain(), req.getScene(), req.getAnalysisDims(),
                req.getExpression(), req.getFilterCondition(), req.getSourceTable(),
                req.getDepFields(), req.getAntiCaliber(),
                before.getOmMetricFqn(), before.getOmMetricId(), GovMetric.SYNC_PENDING,
                before.getSyncedAt(), null,
                me.userId(), null, null);
        govMetricMapper.update(row);

        auditService.recordConfig(cn.infocenter.domain.enums.AuditCategory.DATASOURCE,
                "METRIC_CHANGE", cn.infocenter.domain.enums.AuditBizType.DATASOURCE,
                id, row.getMetricName(), row.getDsId(), null,
                before.getStatus(), row.getStatus(), null,
                toJson(Map.of("from", extraOf(before), "to", extraOf(row))), me);

        schedulePush(id);
        return govMetricMapper.selectById(id);
    }

    @Transactional
    public Map<String, Object> delete(LoginUser me, Long id) {
        GovMetric before = requireRow(id);
        govMetricMapper.deleteById(id);

        auditService.recordConfig(cn.infocenter.domain.enums.AuditCategory.DATASOURCE,
                "METRIC_DELETE", cn.infocenter.domain.enums.AuditBizType.DATASOURCE,
                before.getId(), before.getMetricName(), before.getDsId(), null,
                before.getStatus(), "DELETED", null, toJson(extraOf(before)), me);

        // OM 侧删除也走异步（失败不影响台账删除；审计已留痕，可后续手工清理 OM）
        boolean omDeleted = false;
        String omError = null;
        if (pushService.isEnabled()) {
            try {
                omDeleted = pushService.deleteFromOm(before);
            } catch (Exception e) {
                omError = e.getMessage();
            }
        }
        return new LinkedHashMap<>(java.util.Map.of(
                "deleted", true,
                "omDeleted", omDeleted,
                "omError", omError == null ? "" : omError));
    }

    /** 手动重推（synced_to_om=3 失败态或 0 未同步时可用） */
    public void resync(LoginUser me, Long id) {
        GovMetric row = requireRow(id);
        auditService.recordConfig(cn.infocenter.domain.enums.AuditCategory.DATASOURCE,
                "METRIC_CHANGE", cn.infocenter.domain.enums.AuditBizType.DATASOURCE,
                row.getId(), row.getMetricName(), row.getDsId(), null,
                String.valueOf(row.getSyncedToOm()), String.valueOf(GovMetric.SYNC_PENDING),
                null, "手动重推 OpenMetadata", me);
        schedulePush(id);
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 事务提交后异步推送（AFTER_COMMIT；失败仅记日志与 synced_to_om=3，不影响台账） */
    private void schedulePush(Long id) {
        if (!pushService.isEnabled()) {
            return; // OM 未配置：状态保持「未同步」
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                pushExecutor.submit(() -> {
                    try {
                        GovMetric m = govMetricMapper.selectById(id);
                        if (m != null) {
                            pushService.push(m);
                        }
                    } catch (Exception e) {
                        log.warn("[OM PUSH] 指标 id={} 推送任务异常：{}", id, e.getMessage());
                    }
                });
            }
        });
    }

    /** 写入校验：枚举字面值必须与 OM entity 一致（同步不报错的底线） */
    private void validate(GovMetric m, Long selfId) {
        if (m.getMetricName() == null || m.getMetricName().isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标名称不能为空");
        }
        if (m.getMetricName().trim().length() > 200) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标名称不能超过 200 字");
        }
        if (!METRIC_TYPES.contains(m.getMetricType())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标类型只能是 atomic/derived/derivative");
        }
        if (m.getStatus() == null || !STATUSES.contains(m.getStatus())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标状态只能是 active/draft/deprecated");
        }
        if (m.getAggType() != null && !m.getAggType().isBlank() && !AGG_TYPES.contains(m.getAggType().trim())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "聚合类型字面值非法（须为 OM MetricType 12 种之一）：" + m.getAggType());
        }
        if (m.getUnit() != null && !m.getUnit().isBlank()) {
            String unit = m.getUnit().trim();
            if (!UNITS.contains(unit)) {
                throw new BizException(ErrorCode.INVALID_PARAM, "计量单位字面值非法：" + unit);
            }
            if ("Other".equals(unit) && (m.getCustomUnit() == null || m.getCustomUnit().isBlank())) {
                throw new BizException(ErrorCode.INVALID_PARAM, "unit=Other 时自定义单位必填（如 标识/编号）");
            }
        }
        if (m.getUpdateCycle() != null && !m.getUpdateCycle().isBlank() && !CYCLES.contains(m.getUpdateCycle().trim())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "更新周期字面值非法（8 种之一）：" + m.getUpdateCycle());
        }
        if (m.getDsId() != null) {
            DsDatasource ds = dsMapper.selectById(m.getDsId());
            if (ds == null || ds.getDeletedAt() != null) {
                throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + m.getDsId());
            }
        }
    }

    private GovMetric requireRow(Long id) {
        GovMetric row = govMetricMapper.selectById(id);
        if (row == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "指标不存在：" + id);
        }
        return row;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** 审计 extra：关键字段摘要（不用全量，避免 extra 膨胀） */
    private Map<String, Object> extraOf(GovMetric m) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("metricType", m.getMetricType());
        map.put("aggType", m.getAggType());
        map.put("unit", m.getUnit());
        map.put("updateCycle", m.getUpdateCycle());
        map.put("status", m.getStatus());
        map.put("owner", m.getOwner());
        map.put("domain", m.getDomain());
        map.put("expression", m.getExpression());
        map.put("filterCondition", m.getFilterCondition());
        return map;
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }
}
