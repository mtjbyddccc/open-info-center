package cn.infocenter.metric;

import cn.infocenter.audit.AuditService;
import cn.infocenter.metric.MetricDtos.DepRef;
import cn.infocenter.metric.MetricDtos.MetricCreateRequest;
import cn.infocenter.metric.MetricDtos.MetricMasterUpdateRequest;
import cn.infocenter.metric.MetricDtos.MetricVersionUpdateRequest;
import cn.infocenter.metric.MetricDtos.PublishApplyRequest;
import cn.infocenter.metric.MetricDtos.RollbackApplyRequest;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsAuditor;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.MetricDependency;
import cn.infocenter.domain.entity.MetricDependency;
import cn.infocenter.domain.entity.MetricMaster;
import cn.infocenter.domain.entity.MetricOmSyncLog;
import cn.infocenter.domain.entity.MetricVersion;
import cn.infocenter.domain.entity.MetricVariant;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.entity.TicketApprover;
import cn.infocenter.domain.enums.ApproverStatus;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.AuditorKind;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.domain.enums.StmtClass;
import cn.infocenter.domain.enums.TicketBizType;
import cn.infocenter.domain.enums.TicketStatus;
import cn.infocenter.domain.enums.UserStatus;
import cn.infocenter.mapper.DsAuditorMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.MetricDependencyMapper;
import cn.infocenter.mapper.MetricMasterMapper;
import cn.infocenter.mapper.MetricVariantMapper;
import cn.infocenter.mapper.MetricVersionMapper;
import cn.infocenter.mapper.TicketApproverMapper;
import cn.infocenter.mapper.TicketMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.security.LoginUser;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 指标台账服务（契约 {@code server/api/07-metric-registry.md} V1.0 · 第 1 期）。
 *
 * <p>四层模型：master（身份）→ variant（tag 变体）→ version（口径快照）→ dependency（依赖钉扎）。
 * 第 1 期交付：原子 CRUD + 草稿-发布-回滚 + 版本历史/diff（存量迁移 SQL 在 Flyway V26）。
 *
 * <p>审核形态（2026-12-17 评审定稿）：发布/回滚 = 单人审核（口径审核池勾 1 名、不能选自己），
 * 复用 ticket 工单（biz_type=METRIC，minApprovers=1），approve 后由
 * {@link #applyApprovedTicket} 事务内发布/回拨指针；级联引擎第 3 期、OM 同步第 4 期接入。
 *
 * <p><b>升版边界（2026-12-17 评审）</b>：version 表快照区字段变更走「复制为新草稿→发布」；
 * {@code sourceTable/bizDesc/metricDesc} 读当前值（随 PUT versions/{vid} 原地保存，diff 不含）；
 * {@code domain} 升版（改域走草稿→发布链路，发布时回写 master，不级联）；
 * {@code businessAbbr/owner/scene/analysisDims} 原地更新不升版。
 */
@Service
public class MetricRegistryService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MetricRegistryService.class);

    /** 工单号日期段（T + yyyyMMdd + 6 位序号，同 TicketService） */
    private static final java.time.format.DateTimeFormatter TICKET_NO_DATE =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 指标英文名合法字符（OM 幂等键；与 GovMetricService 同款白名单） */
    private static final java.util.regex.Pattern OM_NAME_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,198}$");

    private static final Set<String> METRIC_TYPES = Set.of("atomic", "derived", "derivative");

    /** 更新周期维持 OM 8 种枚举（2026-12-17：aggType/unit 改自主填写，仅 updateCycle 维持枚举） */
    private static final Set<String> UPDATE_CYCLES = Set.of("Day", "Second", "Minute", "Hour",
            "Week", "Month", "Quarter", "Year");

    /** diff 范围 = 快照固化字段（13 个；sourceTable/bizDesc/metricDesc 读当前值不在范围） */
    private static final List<String> SNAPSHOT_FIELDS = List.of(
            "expression", "filterCondition", "antiCaliber", "domain",
            "aggType", "unit", "customUnit", "updateCycle", "depFields",
            "dsId", "storageLocation", "dbName", "tableName");

    /** 快照区字段中文名（缺失清单 / diff 共用） */
    private static final Map<String, String> FIELD_LABELS = Map.ofEntries(
            Map.entry("expression", "计算公式"),
            Map.entry("filterCondition", "过滤条件"),
            Map.entry("antiCaliber", "不适用场景"),
            Map.entry("domain", "域"),
            Map.entry("aggType", "聚合类型"),
            Map.entry("unit", "计量单位"),
            Map.entry("customUnit", "自定义单位"),
            Map.entry("updateCycle", "更新周期"),
            Map.entry("depFields", "依赖字段"),
            Map.entry("dsId", "来源数据源"),
            Map.entry("storageLocation", "存储位置"),
            Map.entry("dbName", "来源库名"),
            Map.entry("tableName", "来源表名"));

    private final MetricMasterMapper masterMapper;
    private final MetricVariantMapper variantMapper;
    private final MetricVersionMapper versionMapper;
    private final MetricDependencyMapper dependencyMapper;
    private final DsDatasourceMapper dsMapper;
    private final DsAuditorMapper dsAuditorMapper;
    private final TicketMapper ticketMapper;
    private final TicketApproverMapper approverMapper;
    private final SysUserMapper userMapper;
    private final cn.infocenter.ticket.TicketService ticketService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    /** OM 同步（第 4 期）：发布/回滚/级联/废弃/删除钩子 AFTER_COMMIT 推送，失败不影响台账 */
    private final MetricOmSyncService omSyncService;
    /** OM 同步留痕表（om-logs 查询用） */
    private final cn.infocenter.mapper.MetricOmSyncLogMapper omSyncLogMapper;

    public MetricRegistryService(MetricMasterMapper masterMapper,
                                 MetricVariantMapper variantMapper,
                                 MetricVersionMapper versionMapper,
                                 MetricDependencyMapper dependencyMapper,
                                 DsDatasourceMapper dsMapper,
                                 DsAuditorMapper dsAuditorMapper,
                                 cn.infocenter.mapper.TicketMapper ticketMapper,
                                 cn.infocenter.mapper.TicketApproverMapper approverMapper,
                                 cn.infocenter.mapper.SysUserMapper userMapper,
                                 @org.springframework.context.annotation.Lazy cn.infocenter.ticket.TicketService ticketService,
                                 cn.infocenter.audit.AuditService auditService,
                                 ObjectMapper objectMapper,
                                 MetricOmSyncService omSyncService,
                                 cn.infocenter.mapper.MetricOmSyncLogMapper omSyncLogMapper) {
        this.masterMapper = masterMapper;
        this.variantMapper = variantMapper;
        this.versionMapper = versionMapper;
        this.dependencyMapper = dependencyMapper;
        this.dsMapper = dsMapper;
        this.dsAuditorMapper = dsAuditorMapper;
        this.ticketMapper = ticketMapper;
        this.approverMapper = approverMapper;
        this.userMapper = userMapper;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.omSyncService = omSyncService;
        this.omSyncLogMapper = omSyncLogMapper;
    }

    // ==================================================================
    // §2.1 分页列表
    // ==================================================================

    public cn.infocenter.common.api.PageResult<Map<String, Object>> list(String metricType, String domain,
                                                                         String owner, String status,
                                                                         String keyword, boolean pendingOnly,
                                                                         int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<MetricMaster> rows = masterMapper.selectPage(
                blankToNull(metricType), blankToNull(domain), blankToNull(owner), blankToNull(keyword),
                (p - 1) * s, s);
        long total = masterMapper.countPage(
                blankToNull(metricType), blankToNull(domain), blankToNull(owner), blankToNull(keyword));
        List<Map<String, Object>> records = new ArrayList<>();
        for (MetricMaster m : rows) {
            Map<String, Object> view = rowView(m, status);
            if (view == null) {
                continue;
            }
            if (pendingOnly && view.get("pendingFields") instanceof List<?> pf && pf.isEmpty()) {
                continue; // pendingOnly：只返回待补全行
            }
            records.add(view);
        }
        return cn.infocenter.common.api.PageResult.of(records, total, p, s);
    }

    /** 列表行：master 字段 + 变体概要 + pendingFields（返回 null = 被 status 过滤掉） */
    private Map<String, Object> rowView(MetricMaster m, String status) {
        List<MetricVariant> variants = variantMapper.selectByMetricId(m.getId());
        List<Map<String, Object>> variantViews = new ArrayList<>();
        boolean anyMatch = false;
        for (MetricVariant v : variants) {
            if (status != null && !status.isBlank() && !status.equals(v.getStatus())) {
                continue;
            }
            anyMatch = true;
            Map<String, Object> vv = new LinkedHashMap<>();
            vv.put("variantId", v.getId());
            vv.put("tag", v.getTag());
            vv.put("status", v.getStatus());
            vv.put("currentVersionId", v.getCurrentVersionId());
            vv.put("syncedToOm", v.getSyncedToOm());
            vv.put("omMetricFqn", v.getOmMetricFqn());
            variantViews.add(vv);
        }
        if (!anyMatch) {
            return null;
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", m.getId());
        view.put("metricName", m.getMetricName());
        view.put("businessAbbr", m.getBusinessAbbr());
        view.put("metricType", m.getMetricType());
        view.put("owner", m.getOwner());
        view.put("domain", m.getDomain());
        view.put("scene", m.getScene());
        view.put("analysisDims", m.getAnalysisDims());
        view.put("updatedAt", m.getUpdatedAt());
        view.put("variants", variantViews);
        view.put("pendingFields", pendingFieldsOf(m, variants));
        return view;
    }

    public Map<String, Object> detail(Long id) {
        MetricMaster master = requireMaster(id);
        List<MetricVariant> variants = variantMapper.selectByMetricId(id);
        List<Map<String, Object>> variantViews = new ArrayList<>();
        for (MetricVariant v : variants) {
            Map<String, Object> vv = new LinkedHashMap<>();
            vv.put("variantId", v.getId());
            vv.put("tag", v.getTag());
            vv.put("omMetricName", v.getOmMetricName());
            vv.put("status", v.getStatus());
            vv.put("currentVersionId", v.getCurrentVersionId());
            vv.put("syncedToOm", v.getSyncedToOm());
            vv.put("omMetricId", v.getOmMetricId());
            vv.put("omMetricFqn", v.getOmMetricFqn());
            vv.put("syncedAt", v.getSyncedAt());
            vv.put("lastError", v.getLastError());
            if (v.getCurrentVersionId() != null) {
                MetricVersion active = versionMapper.selectById(v.getCurrentVersionId());
                if (active != null) {
                    Map<String, Object> activeView = new LinkedHashMap<>();
                    activeView.put("versionId", active.getId());
                    activeView.put("version", active.getVersion());
                    activeView.put("changeLog", active.getChangeLog());
                    vv.put("activeVersion", activeView);
                }
            }
            variantViews.add(vv);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", master.getId());
        view.put("metricName", master.getMetricName());
        view.put("businessAbbr", master.getBusinessAbbr());
        view.put("metricType", master.getMetricType());
        view.put("owner", master.getOwner());
        view.put("domain", master.getDomain());
        view.put("scene", master.getScene());
        view.put("analysisDims", master.getAnalysisDims());
        view.put("pendingFields", pendingFieldsOf(master, variants));
        view.put("variants", variantViews);
        return view;
    }

    // ==================================================================
    // §2.2 新建指标（一次建三层，无审核；未生效无风险）
    // ==================================================================

    public Map<String, Long> create(LoginUser me, MetricCreateRequest req) {
        if (req == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请求体不能为空");
        }
        String metricName = trimToNull(req.metricName());
        if (metricName == null) throw new BizException(ErrorCode.INVALID_PARAM, "指标名称不能为空");
        if (metricName.length() > 200) throw new BizException(ErrorCode.INVALID_PARAM, "指标名称不能超过 200 字");
        if (!METRIC_TYPES.contains(req.metricType())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标类型只能是 atomic/derived/derivative");
        }
        if (isBlank(req.owner())) throw new BizException(ErrorCode.INVALID_PARAM, "责任人（owner）必填");
        if (isBlank(req.domain())) throw new BizException(ErrorCode.INVALID_PARAM, "域（domain）必填");
        if (isBlank(req.scene())) throw new BizException(ErrorCode.INVALID_PARAM, "适用场景（scene）必填");
        if (req.variant() == null || isBlank(req.variant().omMetricName())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标英文名（omMetricName）必填");
        }
        String omName = req.variant().omMetricName().trim();
        if (!OM_NAME_PATTERN.matcher(omName).matches()) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "指标英文名只能以字母开头，含字母/数字/下划线：" + omName);
        }
        String tag = isBlank(req.variant().tag()) ? "default" : req.variant().tag().trim();
        if (tag.length() > 128) {
            throw new BizException(ErrorCode.INVALID_PARAM, "tag 不能超过 128 字");
        }
        if (masterMapper.selectByName(metricName) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标名称已存在：" + metricName);
        }
        if (variantMapper.selectByOmName(omName) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标英文名已存在：" + omName);
        }
        boolean derived = "derived".equals(req.metricType()) || "derivative".equals(req.metricType());
        List<DepRef> deps = req.dependencies() == null ? List.of() : req.dependencies();
        if (derived && deps.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "派生/衍生指标需至少依赖 1 个原子指标（dependencies）");
        }

        // 依赖候选校验：只允许原子指标 active 变体；dep_version_id 钉其当前 active（不变式 §4.1）
        // 按 depMetricId 去重（uk_dep = (metric_version_id, dep_metric_id)：同原子双 tag 变体会撞唯一键）
        Map<Long, MetricVariant> depVariants = new java.util.LinkedHashMap<>();
        for (DepRef ref : deps) {
            MetricVariant depVariant = variantMapper.selectById(ref.variantId());
            if (depVariant == null || depVariant.getCurrentVersionId() == null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "依赖变体不存在或无 active 版本：" + ref.variantId());
            }
            MetricMaster depMaster = requireMaster(depVariant.getMetricId());
            if (!"atomic".equals(depMaster.getMetricType())) {
                throw new BizException(ErrorCode.INVALID_PARAM, "依赖候选只能是原子指标");
            }
            if (depVariants.putIfAbsent(depMaster.getId(), depVariant) != null) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "同一原子指标只能选一个变体作为依赖：" + depMaster.getMetricName());
            }
        }

        // 1) master
        MetricMaster master = MetricMaster.builder()
                .metricName(metricName)
                .businessAbbr(trimToNull(req.businessAbbr()))
                .metricType(req.metricType())
                .owner(req.owner().trim())
                .domain(req.domain().trim())
                .scene(req.scene().trim())
                .analysisDims(trimToNull(req.analysisDims()))
                .createdBy(me.userId())
                .build();
        masterMapper.insert(master);

        // 2) variant
        MetricVariant variant = MetricVariant.builder()
                .metricId(master.getId())
                .tag(tag)
                .omMetricName(omName)
                .status("draft")
                .currentVersionId(null)
                .syncedToOm(MetricVariant.SYNC_PENDING)
                .createdBy(me.userId())
                .build();
        variantMapper.insert(variant);

        // 3) v1 草稿（快照区允许半成品；domain 随首版落快照）
        MetricVersion draft = MetricVersion.builder()
                .variantId(variant.getId())
                .version(1)
                .status("draft")
                .expression(req.version() == null ? null : trimToNull(req.version().expression()))
                .filterCondition(req.version() == null ? null : trimToNull(req.version().filterCondition()))
                .antiCaliber(req.version() == null ? null : trimToNull(req.version().antiCaliber()))
                .domain(req.domain().trim())
                .sourceTable(req.version() == null ? null : trimToNull(req.version().sourceTable()))
                .dsId(req.version() == null ? null : req.version().dsId())
                .storageLocation(req.version() == null ? null : trimToNull(req.version().storageLocation()))
                .dbName(req.version() == null ? null : trimToNull(req.version().dbName()))
                .tableName(req.version() == null ? null : trimToNullLower(req.version().tableName()))
                .aggType(req.version() == null ? null : trimToNull(req.version().aggType()))
                .updateCycle(req.version() == null ? null : trimToNull(req.version().updateCycle()))
                .unit(req.version() == null ? null : trimToNull(req.version().unit()))
                .customUnit(req.version() == null ? null : trimToNull(req.version().customUnit()))
                .depFields("atomic".equals(req.metricType()) && req.version() != null
                        ? trimToNull(req.version().depFields()) : null)
                .bizDesc(req.version() == null ? null : trimToNull(req.version().bizDesc()))
                .metricDesc(req.version() == null ? null : trimToNull(req.version().metricDesc()))
                .changeLog(req.version() == null ? null : trimToNull(req.version().changeLog()))
                .omSynced(0)
                .cascadeType("manual")
                .createdBy(me.userId())
                .build();
        versionMapper.insert(draft);

        // 4) 依赖钉扎（dep_version_id = 该原子变体当前 active）
        for (MetricVariant dep : depVariants.values()) {
            dependencyMapper.insert(MetricDependency.builder()
                    .metricVersionId(draft.getId())
                    .depMetricId(dep.getMetricId())
                    .depVersionId(dep.getCurrentVersionId())
                    .build());
        }

        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_CREATE", AuditBizType.DATASOURCE,
                master.getId(), master.getMetricName(), null, null,
                null, "draft",
                "新建指标（一次建三层 master+variant+version v1 草稿）",
                toJson(Map.of("masterId", master.getId(), "variantId", variant.getId(), "versionId", draft.getId())),
                me);
        return Map.of("masterId", master.getId(), "variantId", variant.getId(), "versionId", draft.getId());
    }

    // ==================================================================
    // §2.2a 更新非版本触发字段（原地，不升版）
    // ==================================================================

    @Transactional
    public void updateMaster(LoginUser me, Long id, MetricMasterUpdateRequest req) {
        MetricMaster master = requireMaster(id);
        if (notBlank(req.metricName()) || notBlank(req.metricType())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标名称/类型创建后不可修改（改名=新建）");
        }
        if (notBlank(req.domain())) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "domain 为升版字段，请走「复制 active 为新草稿 → 编辑 → publish/apply」链路");
        }
        MetricMaster row = MetricMaster.builder()
                .id(master.getId())
                .businessAbbr(req.businessAbbr() == null ? master.getBusinessAbbr() : trimToNull(req.businessAbbr()))
                .owner(req.owner() == null ? master.getOwner() : req.owner().trim())
                .scene(req.scene() == null ? master.getScene() : req.scene().trim())
                .analysisDims(req.analysisDims() == null ? master.getAnalysisDims() : trimToNull(req.analysisDims()))
                .updatedBy(me.userId())
                .build();
        masterMapper.update(row);
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_CHANGE", AuditBizType.DATASOURCE,
                master.getId(), master.getMetricName(), null, null,
                null, null, "更新非版本触发字段（businessAbbr/owner/scene/analysisDims）", null, me);
    }

    // ==================================================================
    // §2.3 血缘 / 候选
    // ==================================================================

    /** 上游原子（派生/衍生用）：当前 active 版本的全部依赖 */
    public List<Map<String, Object>> upstream(Long metricId) {
        MetricMaster master = requireMaster(metricId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (MetricVariant v : variantMapper.selectByMetricId(master.getId())) {
            if (v.getCurrentVersionId() == null) {
                continue;
            }
            for (MetricDependency dep : dependencyMapper.selectByVersionId(v.getCurrentVersionId())) {
                MetricMaster dm = masterMapper.selectById(dep.getDepMetricId());
                MetricVersion dv = versionMapper.selectById(dep.getDepVersionId());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("depMetricId", dep.getDepMetricId());
                item.put("metricName", dm == null ? null : dm.getMetricName());
                item.put("depVersionId", dep.getDepVersionId());
                item.put("versionNo", dv == null ? null : dv.getVersion());
                out.add(item);
            }
        }
        return out;
    }

    /** 全部下游（递归，含各跳指标与依赖路径）——一期内存递归（§4.5） */
    public List<Map<String, Object>> downstream(Long metricId) {
        requireMaster(metricId);
        Map<Long, Map<String, Object>> visited = new java.util.LinkedHashMap<>();
        collectDownstream(metricId, visited);
        visited.remove(metricId);
        return new ArrayList<>(visited.values());
    }

    private void collectDownstream(Long metricId, Map<Long, Map<String, Object>> visited) {
        for (MetricDependency dep : dependencyMapper.selectByDepMetricId(metricId)) {
            MetricVersion ownerVersion = versionMapper.selectById(dep.getMetricVersionId());
            if (ownerVersion == null) {
                continue;
            }
            MetricVariant ownerVariant = variantMapper.selectById(ownerVersion.getVariantId());
            if (ownerVariant == null) {
                continue;
            }
            Long downstreamId = ownerVariant.getMetricId();
            if (visited.containsKey(downstreamId)) {
                continue;
            }
            MetricMaster dm = masterMapper.selectById(downstreamId);
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("metricId", downstreamId);
            node.put("metricName", dm == null ? null : dm.getMetricName());
            node.put("metricType", dm == null ? null : dm.getMetricType());
            node.put("viaVersionId", dep.getMetricVersionId());
            node.put("depVersionId", dep.getDepVersionId());
            visited.put(downstreamId, node);
            collectDownstream(downstreamId, visited);   // 递归各跳
        }
    }

    // ==================================================================
    // §4 级联引擎（第 3 期）：发布级联跟随 + 级联回滚（不变式 §4.1 维护）
    // ==================================================================

    /**
     * 级联下游收集（血缘展示口径的加固版）：只遍历「published owner 版本」挂的依赖行——
     * selectByDepMetricId 按 dep_metric_id 反查会捞到编辑中草稿的依赖行，
     * 草稿依赖行在草稿发布前不构成不变式约束，级联必须跳过（设计文档 §4.4）。
     * 返回 visited：key = 下游 master id，value = {variantId, metricId, metricName, tag, owner,...}。
     */
    private void collectPublishedDownstream(Long metricId, Map<Long, Map<String, Object>> visited) {
        for (MetricDependency dep : dependencyMapper.selectByDepMetricId(metricId)) {
            MetricVersion ownerVersion = versionMapper.selectById(dep.getMetricVersionId());
            if (ownerVersion == null || !"published".equals(ownerVersion.getStatus())) {
                continue;   // 草稿依赖行不参与级联（§4.4：编辑中草稿不受影响）
            }
            MetricVariant ownerVariant = variantMapper.selectById(ownerVersion.getVariantId());
            if (ownerVariant == null) {
                continue;
            }
            Long downstreamId = ownerVariant.getMetricId();
            if (visited.containsKey(downstreamId)) {
                continue;
            }
            MetricMaster dm = masterMapper.selectById(downstreamId);
            if (dm == null || (dm.getDeleted() != null && dm.getDeleted() == 1)) {
                continue;   // 已软删的下游不级联
            }
            // 只有「指针所指」的 published 版本才构成 active 依赖关系（历史版本不级联）
            if (!ownerVersion.getId().equals(ownerVariant.getCurrentVersionId())) {
                continue;
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("metricId", downstreamId);
            node.put("variantId", ownerVariant.getId());
            node.put("metricName", dm == null ? null : dm.getMetricName());
            node.put("metricType", dm == null ? null : dm.getMetricType());
            node.put("tag", ownerVariant.getTag());
            node.put("owner", dm == null ? null : dm.getOwner());
            node.put("activeVersionId", ownerVersion.getId());
            node.put("activeVersionNo", ownerVersion.getVersion());
            node.put("viaVersionId", dep.getMetricVersionId());
            node.put("depVersionId", dep.getDepVersionId());
            visited.put(downstreamId, node);
            collectPublishedDownstream(downstreamId, visited);   // 深度优先递归各跳
        }
    }

    /**
     * 级联计划快照（§4.5 先算计划后执行）：本变体发布后将自动跟随升版的全部下游清单
     * （published 且指针所指、含二跳及以后），用于 publishApply 时快照进工单 payload
     * 供审核人确认「影响范围」。执行期（approve 锁内）按现状重算，差异只记日志不阻塞（§6.5 第 5 条）。
     */
    private List<Map<String, Object>> buildCascadePlan(Long rootMetricId) {
        Map<Long, Map<String, Object>> visited = new LinkedHashMap<>();
        collectPublishedDownstream(rootMetricId, visited);
        visited.remove(rootMetricId);
        List<Map<String, Object>> plan = new ArrayList<>();
        for (Map<String, Object> node : visited.values()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("metricId", node.get("metricId"));
            entry.put("metricName", node.get("metricName"));
            entry.put("variantId", node.get("variantId"));
            entry.put("tag", node.get("tag"));
            entry.put("action", "follow");
            // 防误冻结：级联条目禁用 "versionId"/"targetVersionId" 键名（selectPendingByPayloadVersion
            // 用 ops_payload LIKE '%"versionId":{vid}%' 匹配），目标版本号用 No 后缀展示
            entry.put("targetVersionNo", null);   // 提交时未知，approve 执行期按现状 +1
            entry.put("viaVersionId", node.get("viaVersionId"));
            plan.add(entry);
        }
        return plan;
    }


    /** 依赖下拉候选（Q7）：atomic 且有 active 变体，按变体返回；tag 仅过滤展示不参与匹配（§10-2） */
    public List<Map<String, Object>> atoms(String keyword, String tag) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MetricVariant v : variantMapper.selectAtomicVariants(blankToNull(tag))) {
            MetricMaster m = masterMapper.selectById(v.getMetricId());
            if (m == null) {
                continue;
            }
            String kw = blankToNull(keyword);
            if (kw != null
                    && !contains(m.getMetricName(), kw)
                    && !contains(m.getBusinessAbbr(), kw)
                    && !contains(v.getOmMetricName(), kw)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("variantId", v.getId());
            item.put("metricId", m.getId());
            item.put("metricName", m.getMetricName() + ("default".equals(v.getTag()) ? "" : "（" + v.getTag() + "）"));
            item.put("tag", v.getTag());
            item.put("activeVersionId", v.getCurrentVersionId());
            out.add(item);
        }
        return out;
    }

    /** 依赖 chip 抽屉：原子变体 active 版本的口径全文（§6.1 variants/{id}/detail） */
    public Map<String, Object> variantDrawer(Long variantId) {
        MetricVariant v = requireVariant(variantId);
        MetricMaster m = requireMaster(v.getMetricId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("variantId", v.getId());
        view.put("metricId", v.getMetricId());
        view.put("metricName", m.getMetricName());
        view.put("tag", v.getTag());
        view.put("activeVersionId", v.getCurrentVersionId());
        if (v.getCurrentVersionId() != null) {
            MetricVersion active = versionMapper.selectById(v.getCurrentVersionId());
            view.put("versionNo", active.getVersion());
            view.put("expression", active.getExpression());
            view.put("filterCondition", active.getFilterCondition());
            view.put("antiCaliber", active.getAntiCaliber());
            view.put("sourceTable", active.getSourceTable());
            view.put("storageLocation", active.getStorageLocation());
            view.put("dbName", active.getDbName());
            view.put("tableName", active.getTableName());
        }
        return view;
    }

    // ==================================================================
    // §3 变体与版本
    // ==================================================================

    /** 新建变体（tag + omMetricName + 首版快照 → v1 草稿） */
    @Transactional
    public Map<String, Object> createVariant(LoginUser me, Long metricId, MetricCreateRequest req) {
        MetricMaster master = requireMaster(metricId);
        String tag = req.variant() == null || isBlank(req.variant().tag()) ? "default" : req.variant().tag().trim();
        if (variantMapper.selectByMetricTag(metricId, tag) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "该指标的 tag 已存在：" + tag);
        }
        String omName = req.variant() == null ? null : trimToNull(req.variant().omMetricName());
        if (omName == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标英文名（omMetricName）必填");
        }
        if (!OM_NAME_PATTERN.matcher(omName).matches()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标英文名格式非法：" + omName);
        }
        if (variantMapper.selectByOmName(omName) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标英文名已存在：" + omName);
        }
        MetricVariant variant = MetricVariant.builder()
                .metricId(metricId)
                .tag(tag)
                .omMetricName(omName)
                .status("draft")
                .syncedToOm(MetricVariant.SYNC_PENDING)
                .createdBy(me.userId())
                .build();
        variantMapper.insert(variant);
        MetricVersion v1 = versionFromRequest(master, req);
        v1.setVariantId(variant.getId());
        v1.setVersion(1);
        v1.setStatus("draft");
        v1.setDomain(master.getDomain());
        v1.setOmSynced(0);
        v1.setCascadeType("manual");
        v1.setCreatedBy(me.userId());
        versionMapper.insert(v1);
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_CREATE", AuditBizType.DATASOURCE,
                master.getId(), master.getMetricName(), null, null,
                null, null, "新建变体 tag=" + tag, toJson(Map.of("variantId", variant.getId())), me);
        return Map.of("variantId", variant.getId(), "versionId", v1.getId());
    }

    public Map<String, Object> variantDetail(Long variantId) {
        MetricVariant v = requireVariant(variantId);
        MetricMaster master = requireMaster(v.getMetricId());
        MetricVersion active = v.getCurrentVersionId() == null ? null : versionMapper.selectById(v.getCurrentVersionId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("variantId", v.getId());
        view.put("metricId", v.getMetricId());
        view.put("metricName", master.getMetricName());
        view.put("metricType", master.getMetricType());
        view.put("tag", v.getTag());
        view.put("omMetricName", v.getOmMetricName());
        view.put("status", v.getStatus());
        view.put("syncedToOm", v.getSyncedToOm());
        view.put("omMetricId", v.getOmMetricId());
        view.put("omMetricFqn", v.getOmMetricFqn());
        view.put("syncedAt", v.getSyncedAt());
        view.put("lastError", v.getLastError());
        view.put("active", active);
        view.put("dependencies", dependencyViewOf(v));   // 依赖回显（第 2 期，前端多选框）
        view.put("versions", versionsOf(v));
        return view;
    }

    public Map<String, Object> versionHistory(Long variantId) {
        MetricVariant v = requireVariant(variantId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("variantId", v.getId());
        view.put("currentVersionId", v.getCurrentVersionId());
        view.put("versions", versionsOf(v));
        return view;
    }

    /**
     * 依赖清单回显（第 2 期，前端可搜索下拉多选框）：优先读编辑中草稿的依赖行，无草稿回退 active 的依赖行。
     * 每项 {@code variantId} = pin 版本行反查的变体 id（对应 DepRef.variantId 回显主键）。
     */
    private List<Map<String, Object>> dependencyViewOf(MetricVariant v) {
        MetricVersion src = latestDraft(v.getId());
        if (src == null && v.getCurrentVersionId() != null) {
            src = versionMapper.selectById(v.getCurrentVersionId());
        }
        if (src == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (MetricDependency dep : dependencyMapper.selectByVersionId(src.getId())) {
            MetricMaster dm = masterMapper.selectById(dep.getDepMetricId());
            MetricVersion pinned = versionMapper.selectById(dep.getDepVersionId());
            Long depVariantId = pinned == null ? null : pinned.getVariantId();
            MetricVariant depVariant = depVariantId == null ? null : variantMapper.selectById(depVariantId);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("variantId", depVariantId);
            item.put("depMetricId", dep.getDepMetricId());
            item.put("metricName", dm == null ? null : dm.getMetricName());
            item.put("tag", depVariant == null ? null : depVariant.getTag());
            item.put("depVersionId", dep.getDepVersionId());
            item.put("versionNo", pinned == null ? null : pinned.getVersion());
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> versionsOf(MetricVariant variant) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (MetricVersion mv : versionMapper.selectByVariantId(variant.getId())) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("versionId", mv.getId());
            o.put("version", mv.getVersion());
            o.put("status", mv.getStatus());
            o.put("changeLog", mv.getChangeLog());
            o.put("cascadeType", mv.getCascadeType());
            o.put("publishedAt", mv.getPublishedAt());
            o.put("publishedBy", mv.getPublishedBy());
            o.put("isCurrent", mv.getId().equals(variant.getCurrentVersionId()));
            list.add(o);
        }
        return list;
    }

    /** 版本差异：字段级，仅快照固化字段（sourceTable/bizDesc/metricDesc 读当前值不在范围） */
    public List<Map<String, Object>> diff(Long fromId, Long toId) {
        MetricVersion from = requireVersion(fromId);
        MetricVersion to = requireVersion(toId);
        List<Map<String, Object>> diffs = new ArrayList<>();
        for (String field : SNAPSHOT_FIELDS) {
            Object fromVal = snapshotValue(from, field);
            Object toVal = snapshotValue(to, field);
            if (!java.util.Objects.equals(fromVal, toVal)) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("field", field);
                d.put("fieldLabel", FIELD_LABELS.getOrDefault(field, field));
                d.put("from", fromVal);
                d.put("to", toVal);
                diffs.add(d);
            }
        }
        return diffs;
    }

    // ==================================================================
    // 草稿编辑（sourceTable/bizDesc/metricDesc/domain 随本接口保存，不升版）
    // ==================================================================

    /** 编辑草稿（仅 draft 且无进行中审核工单；published 409；审核中 40911） */
    @Transactional
    public Map<String, Object> updateDraft(LoginUser me, Long vid, MetricVersionUpdateRequest req) {
        MetricVersion v = requireVersion(vid);
        if (!"draft".equals(v.getStatus())) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "已发布版本只读，请走「复制 active 为新草稿 → 编辑 → 发布」链路");
        }
        requireDraftNotLocked(vid);
        MetricVersion row = MetricVersion.builder()
                .id(v.getId())
                .expression(req.expression() != null ? trimToNull(req.expression()) : v.getExpression())
                .filterCondition(req.filterCondition() != null ? trimToNull(req.filterCondition()) : v.getFilterCondition())
                .antiCaliber(req.antiCaliber() != null ? trimToNull(req.antiCaliber()) : v.getAntiCaliber())
                .domain(trimToNull(req.domain()) != null ? trimToNull(req.domain()) : v.getDomain())
                .sourceTable(trimToNull(req.sourceTable()) != null ? trimToNull(req.sourceTable()) : v.getSourceTable())
                .dsId(req.dsId() != null ? req.dsId() : v.getDsId())
                .storageLocation(trimToNull(req.storageLocation()) != null ? trimToNull(req.storageLocation()) : v.getStorageLocation())
                .dbName(trimToNull(req.dbName()) != null ? trimToNull(req.dbName()) : v.getDbName())
                .tableName(trimToNullLower(req.tableName()) != null ? trimToNullLower(req.tableName()) : v.getTableName())
                .aggType(trimToNull(req.aggType()) != null ? trimToNull(req.aggType()) : v.getAggType())
                .updateCycle(trimToNull(req.updateCycle()) != null ? trimToNull(req.updateCycle()) : v.getUpdateCycle())
                .unit(trimToNull(req.unit()) != null ? trimToNull(req.unit()) : v.getUnit())
                .customUnit(trimToNull(req.customUnit()) != null ? trimToNull(req.customUnit()) : v.getCustomUnit())
                .depFields(req.depFields() != null ? req.depFields().trim() : v.getDepFields())
                .bizDesc(trimToNull(req.bizDesc()) != null ? trimToNull(req.bizDesc()) : v.getBizDesc())
                .metricDesc(trimToNull(req.metricDesc()) != null ? trimToNull(req.metricDesc()) : v.getMetricDesc())
                .changeLog(req.changeLog() != null ? req.changeLog().trim() : v.getChangeLog())
                .build();
        if (notBlank(req.updateCycle()) && !UPDATE_CYCLES.contains(req.updateCycle().trim())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "更新周期字面值非法（8 种之一）：" + req.updateCycle());
        }
        if (req.dsId() != null) {
            requireDatasource(req.dsId());
        }
        // 依赖构成 = 升版字段的一部分，随草稿保存（null=不动，非 null=整体替换；放在版本行更新后同事务执行）
        int depChangeFrom = -1;
        if (req.dependencies() != null) {
            String ownerType = requireMaster(requireVariant(v.getVariantId()).getMetricId()).getMetricType();
            if ("atomic".equals(ownerType) && !req.dependencies().isEmpty()) {
                throw new BizException(ErrorCode.INVALID_PARAM, "原子指标不支持依赖（dependencies），请置空或不传");
            }
            depChangeFrom = dependencyMapper.selectByVersionId(v.getId()).size();
            replaceDependencies(v.getId(), req.dependencies());
        }
        versionMapper.updateDraft(row);
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_CHANGE", AuditBizType.DATASOURCE,
                v.getId(), "metric_version#" + v.getId(), null, null,
                null, null,
                depChangeFrom < 0 ? "编辑草稿 v" + v.getVersion()
                        : "编辑草稿 v" + v.getVersion() + "（依赖 " + depChangeFrom + "→" + req.dependencies().size() + "）",
                null, me);
        return Map.of("versionId", v.getId(), "version", v.getVersion());
    }

    /** 复制 active 为新草稿（传入草稿时幂等返回该草稿；已有草稿时幂等返回已有草稿） */
    @Transactional
    public Map<String, Object> editAsNewDraft(LoginUser me, Long vid) {
        MetricVersion from = requireVersion(vid);
        MetricVariant variant = requireVariant(from.getVariantId());
        if (!"published".equals(from.getStatus())) {
            // 传入本身是草稿：幂等——直接返回该草稿
            return Map.of("versionId", from.getId(), "version", from.getVersion(), "idempotent", true);
        }
        MetricVersion existing = latestDraft(variant.getId());
        if (existing != null) {
            return Map.of("versionId", existing.getId(), "version", existing.getVersion(), "idempotent", true);
        }
        MetricVersion draft = copyAsDraft(from, nextVersion(variant.getId()), "manual");
        draft.setCreatedBy(me.userId());
        versionMapper.insert(draft);
        // 依赖随版本复制（第 2 期）：active 的依赖行原样带入新草稿（pin 保留审计值，重钉由发布校验兜底）
        for (MetricDependency dep : dependencyMapper.selectByVersionId(from.getId())) {
            dependencyMapper.insert(MetricDependency.builder()
                    .metricVersionId(draft.getId())
                    .depMetricId(dep.getDepMetricId())
                    .depVersionId(dep.getDepVersionId())
                    .build());
        }
        MetricMaster master = requireMaster(variant.getMetricId());
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_CHANGE", AuditBizType.DATASOURCE,
                variant.getMetricId(), master.getMetricName(), null, null,
                "v" + from.getVersion(), "v" + draft.getVersion() + "（草稿）",
                "复制 active 为新草稿", null, me);
        return Map.of("versionId", draft.getId(), "version", draft.getVersion(), "idempotent", false);
    }

    /** 复制 active 为新草稿（快照区 + 读当前值三列全部带入；cascadeType 由调用方指定：manual/follow/rollback-cascade） */
    private MetricVersion copyAsDraft(MetricVersion src, int nextVersion, String cascadeType) {
        return MetricVersion.builder()
                .variantId(src.getVariantId())
                .version(nextVersion)
                .status("draft")
                .expression(src.getExpression())
                .filterCondition(src.getFilterCondition())
                .antiCaliber(src.getAntiCaliber())
                .domain(src.getDomain())
                .sourceTable(src.getSourceTable())
                .dsId(src.getDsId())
                .storageLocation(src.getStorageLocation())
                .dbName(src.getDbName())
                .tableName(src.getTableName())
                .aggType(src.getAggType())
                .updateCycle(src.getUpdateCycle())
                .unit(src.getUnit())
                .customUnit(src.getCustomUnit())
                .depFields(src.getDepFields())
                .bizDesc(src.getBizDesc())
                .metricDesc(src.getMetricDesc())
                .changeLog(src.getChangeLog())
                .omSynced(0)
                .cascadeType(cascadeType)
                .createdBy(src.getCreatedBy())
                .build();
    }

    // ==================================================================
    // 审核提交（单人审核：发布 / 回滚；勾 1 名口径审核池审核人，不能选自己）
    // ==================================================================

    /** 提交发布审核（publish/apply）：必填校验一次报全 → 建 METRIC 工单（minApprovers=1） */
    @Transactional
    public TicketView publishApply(LoginUser me, Long vid, PublishApplyRequest req) {
        MetricVersion draft = requireVersion(vid);
        MetricVariant variant = requireVariant(draft.getVariantId());
        MetricMaster master = requireMaster(variant.getMetricId());
        if (!"draft".equals(draft.getStatus())) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "published 版本不可发布，请走「复制为新草稿」后重新提交");
        }
        requireDraftNotLocked(vid);
        List<String> missing = validateForPublish(draft, master, variant);
        if (!missing.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "发布必填缺失：" + String.join("、", missing));
        }
        // 依赖钉扎校验（契约 §4.1 / 设计文档 §4.4）：草稿 pin ≡ 各原子当前 active，不一致 40912 拦截重提
        List<String> pins = pinConflicts(draft.getId());
        if (!pins.isEmpty()) {
            throw new BizException(ErrorCode.OPTIMISTIC_CONFLICT, String.join("；", pins));
        }
        requireAuditor(me, req == null ? null : req.auditorUserId());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("op", "PUBLISH");
        payload.put("variantId", variant.getId());
        payload.put("versionId", draft.getId());
        payload.put("versionNo", draft.getVersion());
        payload.put("metricId", master.getId());
        payload.put("metricName", master.getMetricName());
        payload.put("changeLog", draft.getChangeLog());
        payload.put("dependencies", dependencyMapper.selectByVersionId(draft.getId()).stream()
                .map(d -> Map.of("depMetricId", d.getDepMetricId(), "depVersionId", d.getDepVersionId()))
                .toList());
        // 级联计划快照（§4.5/§6.5 第 5 条）：提交时刻的下游影响范围，供审核人确认；
        // approve 执行期按现状重算，差异只记日志不阻塞
        payload.put("cascadePlan", buildCascadePlan(master.getId()));

        String title = "指标审核：发布「" + master.getMetricName() + "」 v" + draft.getVersion();
        Ticket t = insertMetricTicket(me, "PUBLISH", title, payload, List.of(req.auditorUserId()));
        auditService.recordTicket(t, AuditAction.SUBMIT, TicketStatus.DRAFT, TicketStatus.PENDING,
                me.userId(), me.name(), me.deptName(), operatorRoleOf(me),
                title + "，勾选 1 名口径审核人");
        return ticketService.toViewPublic(t);
    }

    /** 提交回滚审核（rollback/apply；第 1 期仅本变体指针回拨，级联回滚第 3 期） */
    @Transactional
    public TicketView rollbackApply(LoginUser me, Long variantId, RollbackApplyRequest req) {
        MetricVariant variant = requireVariant(variantId);
        MetricMaster master = requireMaster(variant.getMetricId());
        if (req == null || req.targetVersionId() == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "targetVersionId 必填");
        }
        MetricVersion target = requireVersion(req.targetVersionId());
        if (!variant.getId().equals(target.getVariantId())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "目标版本不属于该变体");
        }
        if (!"published".equals(target.getStatus())) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "回滚目标必须是已发布版本");
        }
        if (variant.getCurrentVersionId() == null) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "该变体还没有生效版本，无可回滚");
        }
        if (target.getId().equals(variant.getCurrentVersionId())) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "目标版本已是当前生效版本，无需回滚");
        }
        requireAuditor(me, req.auditorUserId());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("op", "ROLLBACK");
        payload.put("variantId", variant.getId());
        payload.put("metricId", master.getId());
        payload.put("metricName", master.getMetricName());
        payload.put("targetVersionId", target.getId());
        payload.put("targetVersionNo", target.getVersion());
        payload.put("currentVersionId", variant.getCurrentVersionId()); // 乐观校验快照（§4.6）
        payload.put("currentVersionNo",
                versionOf(variant.getCurrentVersionId()) == null ? null
                        : versionOf(variant.getCurrentVersionId()).getVersion());

        String title = "指标审核：回滚「" + master.getMetricName() + "」至 v" + target.getVersion();
        Ticket t = insertMetricTicket(me, "ROLLBACK", title, payload, List.of(req.auditorUserId()));
        auditService.recordTicket(t, AuditAction.SUBMIT, TicketStatus.DRAFT, TicketStatus.PENDING,
                me.userId(), me.name(), me.deptName(), operatorRoleOf(me),
                title + "，审核人：" + req.auditorUserId());
        return ticketService.toViewPublic(t);
    }

    /**
     * METRIC 工单审批通过钩子（TicketService.tryFinishApproval 调用；事务内、幂等）。
     * PUBLISH：锁内二次查库乐观校验 → 发布 + 拨指针 + domain 回写 → 审计 METRIC_PUBLISH → 级联跟随；
     * ROLLBACK：指针乐观校验 → 指针回拨 → 级联回滚；
     * DEPRECATE / DELETE：会签全票通过 → 级联废弃 / 软删 + 依赖记录清除 + OM 占位。
     * OM 同步第 4 期接入（AFTER_COMMIT）。
     */
    @Transactional
    public void applyApprovedTicket(Ticket t) {
        if (t == null || t.getBizType() != TicketBizType.METRIC) {
            return;
        }
        Map<String, Object> payload = readPayload(t.getOpsPayload());
        switch (String.valueOf(payload.get("op"))) {
            case "PUBLISH" -> applyPublish(payload, t);
            case "ROLLBACK" -> applyRollback(payload, t);
            case "DEPRECATE" -> applyDeprecate(payload, t);
            case "DELETE" -> applyDelete(payload, t);
            default -> { /* 未知操作不落库 */ }
        }
    }

    private void applyPublish(Map<String, Object> payload, Ticket t) {
        Long versionId = longOrNull(payload.get("versionId"));
        if (versionId == null) {
            return;
        }
        MetricVersion v = versionMapper.selectById(versionId);
        if (v == null) {
            return; // 幂等：版本已被删
        }
        // 锁内二次查库（乐观校验 §4.6）：草稿已被并发发布 → 拒绝并留审计
        if (!"draft".equals(v.getStatus())) {
            throw new BizException(ErrorCode.OPTIMISTIC_CONFLICT, "该草稿已被并发发布，工单执行终止");
        }
        // 锁内二次钉扎校验（乐观校验 §4.6）：审批期间上游原子又升版 → 40912，
        // 异常向上抛使 tryFinishApproval 整体回滚（工单留 PENDING），提交人跟随后重提
        List<String> pins = pinConflicts(v.getId());
        if (!pins.isEmpty()) {
            throw new BizException(ErrorCode.OPTIMISTIC_CONFLICT,
                    "审批通过时台账已变化：" + String.join("；", pins) + "；请通知提交人重新提交审核");
        }
        MetricVariant variant = variantMapper.selectById(v.getVariantId());
        MetricMaster master = masterMapper.selectById(variant.getMetricId());
        // 发布 + 拨指针（同事务；publish 语句带 draft 守卫，0 行 = 并发已动）
        if (versionMapper.publish(v.getId(), t.getCreatedBy(), "manual") == 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "发布失败：版本状态已变化");
        }
        variantMapper.updatePointer(variant.getId(), "published", v.getId());
        // domain 升版字段：发布时把版本快照回写主表（改域不级联，2026-12-17 评审）
        if (notBlank(v.getDomain())) {
            masterMapper.updateDomain(v.getDomain(), master.getId());
        }
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_PUBLISH", AuditBizType.DATASOURCE,
                master.getId(), master.getMetricName(), null, null,
                "draft", "v" + v.getVersion(),
                "发布审核通过（工单 " + t.getTicketNo() + "）",
                toJson(Map.of("versionId", v.getId(), "versionNo", v.getVersion())),
                null);
        // ★ 发布级联跟随（§4.2 方案 A）：审核通过一条龙——本变体发布后按执行时刻下游现状
        // 递归跟随；与提交时 cascadePlan 快照的差异只记日志不阻塞（§6.5 第 5 条）
        logCascadeDiff(payload, master.getId());
        Map<Long, String> visited = new LinkedHashMap<>();
        int cascadeCount = cascadeFollow(master.getId(), master.getMetricName(), v, t, visited);
        if (cascadeCount > 0) {
            log.info("级联跟随完成：工单 {} 发布 {} v{}，跟随升版 {} 个下游",
                    t.getTicketNo(), master.getMetricName(), v.getVersion(), cascadeCount);
        }
        // OM 同步（第 4 期 §6.2）：AFTER_COMMIT 推送 active 内容（更新为主，失败不影响台账，留痕补偿）
        if (cascadeCount == 0) {
            omSyncService.schedulePush(variant.getId(), null);
        }
    }

    /**
     * 发布级联跟随（§4.2，深度优先递归）：对 metricId 的每个 published 下游
     * （依赖行挂在其指针所指版本上），复制 active + 依赖重钉各原子当前 active + 直接发布
     * （cascade_type=follow）+ 拨指针，再递归本下游的下游。
     * publish 语句的 WHERE status='draft' 守卫保证并发抢占时 0 行 → 幂等跳过。
     *
     * @return 本轮实际跟随升版的下游数（含递归各跳）
     */
    private int cascadeFollow(Long metricId, String upstreamName, MetricVersion newActiveVersion,
                              Ticket ticket, Map<Long, String> visited) {
        int count = 0;
        for (MetricDependency dep : dependencyMapper.selectByDepMetricId(metricId)) {
            MetricVersion ownerVersion = versionMapper.selectById(dep.getMetricVersionId());
            if (ownerVersion == null || !"published".equals(ownerVersion.getStatus())) {
                continue;   // 草稿依赖行跳过（§4.4）
            }
            MetricVariant dVariant = variantMapper.selectById(ownerVersion.getVariantId());
            if (dVariant == null || !ownerVersion.getId().equals(dVariant.getCurrentVersionId())) {
                continue;   // 历史版本（指针未指向）不级联
            }
            MetricMaster dm = masterMapper.selectById(dVariant.getMetricId());
            if (dm == null || (dm.getDeleted() != null && dm.getDeleted() == 1)) {
                continue;
            }
            if (visited.containsKey(dm.getId())) {
                continue;   // 防环防重：同一指标被多跳触达只处理一次
            }
            visited.put(dm.getId(), dm.getMetricName());
            // 1) 复制其 active 为新草稿（follow）
            MetricVersion dActive = versionMapper.selectById(dVariant.getCurrentVersionId());
            if (dActive == null) {
                continue;   // 指针悬空（理论不发生），防御跳过
            }
            MetricVersion draft = copyAsDraft(dActive, nextVersion(dVariant.getId()), "follow");
            draft.setChangeLog("级联跟随 " + upstreamName + "（上游升版至 v" + newActiveVersion.getVersion() + "）");
            draft.setCreatedBy(ticket.getCreatedBy());
            versionMapper.insert(draft);
            // 2) 依赖重钉：全部依赖对齐各原子「当前 active」（恢复不变式 §4.1，不止被发布原子）
            for (MetricDependency old : dependencyMapper.selectByVersionId(dActive.getId())) {
                Long pin = currentActiveOf(old.getDepMetricId());
                if (pin == null) {
                    // 上游原子已无 active（并发废弃等）：保留原 pin，由乐观校验/对账兜底
                    dependencyMapper.insert(MetricDependency.builder()
                            .metricVersionId(draft.getId())
                            .depMetricId(old.getDepMetricId())
                            .depVersionId(old.getDepVersionId())
                            .build());
                    log.warn("级联跟随：下游 {} 的上游原子 {} 已无 active 版本，保留原 pin",
                            dm.getMetricName(), old.getDepMetricId());
                    continue;
                }
                dependencyMapper.insert(MetricDependency.builder()
                        .metricVersionId(draft.getId())
                        .depMetricId(old.getDepMetricId())
                        .depVersionId(pin)
                        .build());
            }
            // 3) 直接发布 + 拨指针（publish 带 draft 守卫：0 行 = 并发已动，跳过）
            if (versionMapper.publish(draft.getId(), ticket.getCreatedBy(), "follow") > 0) {
                variantMapper.updatePointer(dVariant.getId(), "published", draft.getId());
                auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_PUBLISH", AuditBizType.DATASOURCE,
                        dm.getId(), dm.getMetricName(), null, null,
                        "v" + dActive.getVersion(), "v" + draft.getVersion(),
                        "级联跟随发布（上游 " + upstreamName + " 升版，工单 " + ticket.getTicketNo() + "）",
                        toJson(Map.of("cascadeType", "follow", "ticketNo", ticket.getTicketNo())), null);
                count++;
                // OM 同步（第 4 期 §5.2）：级联跟随的新 active 内容推送（更新为主，AFTER_COMMIT）
                omSyncService.schedulePush(dVariant.getId(), null);
                // 4) 递归：本变体新 active 成为下一跳的输入
                count += cascadeFollow(dm.getId(), dm.getMetricName(), draft, ticket, visited);
            } else {
                log.warn("级联跟随：下游 {} 新草稿发布被并发抢占（0 行），跳过 metricId={}",
                        dm.getMetricName(), dm.getId());
            }
        }
        return count;
    }

    /** 某原子指标 default 变体的当前 active 版本 id（重钉用；无返回 null） */
    private Long currentActiveOf(Long depMetricId) {
        for (MetricVariant v : variantMapper.selectByMetricId(depMetricId)) {
            if (v.getCurrentVersionId() != null) {
                return v.getCurrentVersionId();
            }
        }
        return null;
    }

    /**
     * 级联快照差异比对（§6.5 第 5 条）：approve 执行期按现状重算下游清单，
     * 与提交时 cascadePlan 快照比对，差异只记日志不阻塞（审核人确认的是「影响范围」而非「逐行内容」）。
     */
    private void logCascadeDiff(Map<String, Object> payload, Long rootMetricId) {
        try {
            Object snapshotObj = payload.get("cascadePlan");
            List<Long> snapshotIds = new ArrayList<>();
            if (snapshotObj instanceof List<?> snapshot) {
                for (Object o : snapshot) {
                    Long id = o instanceof Map<?, ?> m ? longOrNull(m.get("metricId")) : null;
                    if (id != null) {
                        snapshotIds.add(id);
                    }
                }
            }
            Map<Long, Map<String, Object>> visited = new LinkedHashMap<>();
            collectPublishedDownstream(rootMetricId, visited);
            visited.remove(rootMetricId);
            List<Long> nowIds = new ArrayList<>(visited.keySet());
            List<Long> added = nowIds.stream().filter(id -> !snapshotIds.contains(id)).toList();
            List<Long> removed = snapshotIds.stream().filter(id -> !nowIds.contains(id)).toList();
            if (!added.isEmpty() || !removed.isEmpty()) {
                log.info("级联快照差异（不阻塞，留痕）：工单执行期下游与提交快照不同 metricId={} 新增={} 消失={}",
                        rootMetricId, added, removed);
            }
        } catch (Exception e) {
            log.warn("级联快照比对失败（忽略，不阻塞执行）：{}", e.getMessage());
        }
    }

    private void applyRollback(Map<String, Object> payload, Ticket t) {
        Long variantId = longOrNull(payload.get("variantId"));
        Long targetVersionId = longOrNull(payload.get("targetVersionId"));
        if (variantId == null || targetVersionId == null) {
            return;
        }
        MetricVariant variant = variantMapper.selectById(variantId);
        if (variant == null) {
            return; // 幂等：变体已被删
        }
        MetricVersion target = versionMapper.selectById(targetVersionId);
        if (target == null || !"published".equals(target.getStatus())) {
            throw new BizException(ErrorCode.NOT_FOUND, "回滚目标版本不存在或不可用");
        }
        // 乐观校验：指针已被人动过 → 拒绝（§4.6）
        if (variant.getCurrentVersionId() == null
                || !variant.getCurrentVersionId().equals(longOrNull(payload.get("currentVersionId")))) {
            throw new BizException(ErrorCode.OPTIMISTIC_CONFLICT,
                    "台账状态已变化（当前生效版本已不是提交回滚时所见），请重新提交回滚审核");
        }
        variantMapper.updatePointer(variantId, "published", targetVersionId);
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_ROLLBACK", AuditBizType.DATASOURCE,
                variant.getMetricId(), str(payload.get("metricName")), null, null,
                "v" + str(payload.get("currentVersionNo")), "v" + str(payload.get("targetVersionNo")),
                "回滚审核通过（工单 " + t.getTicketNo() + "）", null, null);
        // ★ 级联回滚（§4.3，深度优先）：按回滚后 active（target）的依赖快照递归恢复不变式——
        // 被依赖原子 X：active==快照版本跳过 / 目标版本可用→指针回拨 / 无匹配→新建 +1 重钉发布
        Map<Long, String> visited = new LinkedHashMap<>();
        visited.put(variant.getMetricId(), str(payload.get("metricName")));   // 根不再级联
        for (MetricDependency dep : dependencyMapper.selectByVersionId(targetVersionId)) {
            rollbackCascade(dep.getDepMetricId(), dep.getDepVersionId(), t, visited);
        }
        // OM 同步（第 4 期 §5.2）：回滚后 active 内容推送（更新为主，AFTER_COMMIT，失败留痕补偿）
        omSyncService.schedulePush(variantId, null);
    }

    /**
     * 级联回滚（设计文档 §4.3，深度优先）：被依赖原子 X 的回拨目标 =
     * 依赖快照里 {@code dep_version_id} 指向的那行本身（X 自己的某个 published 版本）。
     * 三动作：active==目标版本 → 跳过；目标版本是 X 历史 published → 指针回拨
     * （updatePointerGuarded 守卫，0 行 = 并发已动 → 40912）；目标不可用 → 新建 +1 版本
     * （内容=当前 active + 依赖重钉目标版本，cascade_type=rollback-cascade）。
     * 事务边界：随 approve @Transactional，任何一步失败整体回退（§6.5 第 7 条）。
     */
    private void rollbackCascade(Long depMetricId, Long targetDepVersionId, Ticket t, Map<Long, String> visited) {
        if (targetDepVersionId == null || visited.containsKey(depMetricId)) {
            return;   // 防环防重
        }
        MetricVersion xv = versionMapper.selectById(targetDepVersionId);
        if (xv == null) {
            return;   // 目标版本已删（悬空 pin），跳过由对账兜底
        }
        MetricVariant xVariant = variantMapper.selectById(xv.getVariantId());
        MetricMaster xm = xVariant == null ? null : masterMapper.selectById(xVariant.getMetricId());
        if (xm == null || (xm.getDeleted() != null && xm.getDeleted() == 1)) {
            return;   // 已软删的原子不回滚
        }
        visited.put(depMetricId, xm.getMetricName());
        // 动作 1：跳过 —— X 当前 active 已是目标版本（不变式已满足）
        if (xv.getId().equals(xVariant.getCurrentVersionId())) {
            return;
        }
        // 动作 2：目标版本是 X 的历史 published 版本 → 指针回拨（守卫语句，0 行 = 并发已动 → 40912）
        if ("published".equals(xv.getStatus())
                && variantMapper.updatePointerGuarded(xVariant.getId(), "published", xv.getId(),
                        xVariant.getCurrentVersionId()) > 0) {
            MetricVersion from = xVariant.getCurrentVersionId() == null
                    ? null : versionMapper.selectById(xVariant.getCurrentVersionId());
            auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_ROLLBACK", AuditBizType.DATASOURCE,
                    xVariant.getMetricId(), xm.getMetricName(), null, null,
                    "v" + (from == null ? "?" : from.getVersion()), "v" + xv.getVersion(),
                        "级联回滚指针回拨（工单 " + t.getTicketNo() + "）",
                    toJson(Map.of("cascadeType", "rollback-cascade", "ticketNo", t.getTicketNo())), null);
            // OM 同步（第 4 期）：回拨后的 active 内容推送
            omSyncService.schedulePush(xVariant.getId(), null);
        } else {
            // 动作 3：无匹配（目标版本不可用/指针为空）→ 新建 +1 版本（内容=当前 active + 依赖重钉）
            if (xVariant.getCurrentVersionId() == null) {
                log.warn("级联回滚：原子 {} 无 active 版本，无法新建重钉，跳过（metricId={}）",
                        xm.getMetricName(), xm.getId());
                return;
            }
            MetricVersion active = versionMapper.selectById(xVariant.getCurrentVersionId());
            MetricVersion draft = copyAsDraft(active, nextVersion(xVariant.getId()), "rollback-cascade");
            draft.setChangeLog("级联回滚重钉（依赖原子回滚至 v" + xv.getVersion() + "，工单 " + t.getTicketNo() + "）");
            draft.setCreatedBy(t.getCreatedBy());
            versionMapper.insert(draft);
            // 重钉：对齐各依赖原子「当前 active」，其中被回滚原子（X 自身）钉回目标版本
            for (MetricDependency old : dependencyMapper.selectByVersionId(active.getId())) {
                Long pin = old.getDepMetricId().equals(xm.getId())
                        ? xv.getId() : currentActiveOf(old.getDepMetricId());
                if (pin == null) {
                    pin = old.getDepVersionId();   // 兜底：上游无 active 时保留原 pin
                }
                dependencyMapper.insert(MetricDependency.builder()
                        .metricVersionId(draft.getId())
                        .depMetricId(old.getDepMetricId())
                        .depVersionId(pin)
                        .build());
            }
            if (versionMapper.publish(draft.getId(), t.getCreatedBy(), "rollback-cascade") > 0) {
                variantMapper.updatePointer(xVariant.getId(), "published", draft.getId());
                auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_ROLLBACK", AuditBizType.DATASOURCE,
                        xm.getId(), xm.getMetricName(), null, null,
                        "v" + active.getVersion(), "v" + draft.getVersion(),
                        "级联回滚新建版本（依赖重钉，工单 " + t.getTicketNo() + "）",
                        toJson(Map.of("cascadeType", "rollback-cascade", "ticketNo", t.getTicketNo())), null);
                // OM 同步（第 4 期）：新建版本发布后的 active 内容推送
                omSyncService.schedulePush(xVariant.getId(), null);
            } else {
                log.warn("级联回滚：原子 {} 新建版本发布被并发抢占（0 行），跳过", xm.getMetricName());
            }
        }
        // 深度优先：X（目标版本）的每个依赖原子继续递归
        for (MetricDependency next : dependencyMapper.selectByVersionId(xv.getId())) {
            rollbackCascade(next.getDepMetricId(), next.getDepVersionId(), t, visited);
        }
    }

    // ==================================================================
    // 废弃 / 删除（多人会签 §4.3/§5.3：血缘快照 → 下游 owner 全票会签）
    // ==================================================================

    /**
     * 提交废弃审核（变体级，多人会签）：血缘快照找出全部下游 master，逐个解析 owner（姓名）→
     * user id 建会签工单（全票制，minApprovers = approverCount = 本轮待投票人数）。
     * 驳回重发（方案 A）：请求体带 retryFromTicketId → 继承上一单 APPROVED 名单（终态插行），
     * 仅驳回者重新投票；无下游时无需会签，直接废弃。
     */
    @Transactional
    public TicketView deprecateApply(LoginUser me, Long variantId, MetricDtos.DeprecateApplyRequest req) {
        MetricVariant variant = requireVariant(variantId);
        MetricMaster master = requireMaster(variant.getMetricId());
        if (!"published".equals(variant.getStatus())) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "草稿变体无需废弃审核，请直接删除该变体");
        }
        if (variant.getCurrentVersionId() == null) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "该变体无生效版本，无可废弃");
        }
        // 血缘快照锁定会签池（§5.3 第 1 条）：提交那一刻的下游清单（展示进 payload）
        Map<Long, Map<String, Object>> visited = new LinkedHashMap<>();
        collectPublishedDownstream(master.getId(), visited);
        visited.remove(master.getId());
        // 防误冻结：废弃/删除工单 payload 禁用 "versionId" 键（requireDraftNotLocked 用
        // ops_payload LIKE '%"versionId":{vid}%' 匹配），这里只有 variantId/metricId 键
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("op", "DEPRECATE");
        payload.put("variantId", variant.getId());
        payload.put("metricId", master.getId());
        payload.put("metricName", master.getMetricName());
        payload.put("tag", variant.getTag());
        payload.put("downstream", new ArrayList<>(visited.values()));
        // 会签工单：会签池 = 血缘快照全部下游 owner（insertCosignTicket 内做 owner 解析 +
        // 方案 A 驳回重发继承）；无下游时无需会签，直接执行废弃
        if (visited.isEmpty()) {
            Map<String, Object> directPayload = new LinkedHashMap<>();
            directPayload.put("op", "DEPRECATE");
            directPayload.put("variantId", variant.getId());
            applyDeprecate(directPayload,
                    Ticket.builder().id(null).ticketNo("DIRECT").createdBy(me.userId()).build());
            auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_DEPRECATE", AuditBizType.DATASOURCE,
                    master.getId(), master.getMetricName(), null, null,
                    "published", "deprecated", "无下游直接废弃（不走会签）", null, me);
            return null;   // 无下游直接生效，无工单可返回
        }
        Ticket t = insertCosignTicket(me, master, "DEPRECATE",
                "指标会签：废弃「" + master.getMetricName() + "」", payload,
                req == null ? null : req.retryFromTicketId());
        auditService.recordTicket(t, AuditAction.SUBMIT, TicketStatus.DRAFT, TicketStatus.PENDING,
                me.userId(), me.name(), me.deptName(), operatorRoleOf(me),
                "提交废弃会签（全票制，会签人 = 血缘快照全部下游 owner）");
        return ticketService.toViewPublic(t);
    }

    /**
     * 提交删除审核（DELETE /metrics/{id}/apply）：通过后软删 master + 级联废弃 + OM 硬删占位，
     * 多人会签链路同废弃（§5.3）。
     */
    @Transactional
    public TicketView deleteApply(LoginUser me, Long metricId, MetricDtos.DeleteApplyRequest req) {
        MetricMaster master = requireMaster(metricId);
        List<MetricVariant> variants = variantMapper.selectByMetricId(metricId);
        boolean anyPublished = variants.stream().anyMatch(v ->
                "published".equals(v.getStatus()) && v.getCurrentVersionId() != null);
        if (!anyPublished) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "该指标无已发布变体，无需会签（可直接处理草稿数据）");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("op", "DELETE");
        payload.put("metricId", master.getId());
        payload.put("metricName", master.getMetricName());
        payload.put("variantCount", variants.size());
        Ticket t = insertCosignTicket(me, master, "DELETE",
                "指标会签：删除「" + master.getMetricName() + "」", payload,
                req == null ? null : req.retryFromTicketId());
        auditService.recordTicket(t, AuditAction.SUBMIT, TicketStatus.DRAFT, TicketStatus.PENDING,
                me.userId(), me.name(), me.deptName(), operatorRoleOf(me),
                "提交删除会签（全票通过后软删 master + 级联废弃 + OM 硬删下线）");
        return ticketService.toViewPublic(t);
    }

    /**
     * OM 手动重推（om-resync，对账兜底 §5.3 第 4 条）：同步推送变体 active 内容，
     * 结果即时返回（不排队）；变体不存在 / 无 active / 推送失败均返回 false（前端提示）。
     */
    public Map<String, Object> omResync(Long variantId) {
        MetricVariant variant = requireVariant(variantId);
        if (variant.getCurrentVersionId() == null) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "该变体无生效版本，无可推送内容");
        }
        boolean ok = omSyncService.resync(variantId);
        return Map.of("variantId", variantId,
                "omMetricName", variant.getOmMetricName() == null ? "" : variant.getOmMetricName(),
                "synced", ok);
    }

    /** OM 同步留痕（om-logs，§6.1）：metric_om_sync_log 倒序分页 */
    public cn.infocenter.common.api.PageResult<Map<String, Object>> omLogs(Long variantId, int page, int size) {
        requireVariant(variantId);   // 变体存在性校验
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<MetricOmSyncLog> rows = omSyncLogMapper.selectPageByVariant(variantId, (p - 1) * s, s);
        List<Map<String, Object>> records = new ArrayList<>();
        for (MetricOmSyncLog r : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", r.getId());
            item.put("variantId", r.getVariantId());
            item.put("op", r.getOp());
            item.put("targetVersionId", r.getTargetVersionId());
            item.put("omMetricName", r.getOmMetricName());
            item.put("status", r.getStatus());
            item.put("retryCount", r.getRetryCount());
            item.put("lastError", r.getLastError());
            item.put("createdAt", r.getCreatedAt());
            records.add(item);
        }
        return cn.infocenter.common.api.PageResult.of(records, records.size(), p, s);
    }

    /** 口径审核池候选（ds_id=0, kind=CALIBER；同构 GovMetricController.auditors） */
    public List<Map<String, Object>> auditors() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (SysUser u : listCaliberAuditors()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", u.getId());
            item.put("username", u.getUsername());
            item.put("name", u.getName());
            item.put("deptName", u.getDeptName());
            items.add(item);
        }
        return items;
    }

    private List<SysUser> listCaliberAuditors() {
        List<DsAuditor> pool = dsAuditorMapper.selectActivePlatformPool(AuditorKind.CALIBER.name());
        if (pool.isEmpty()) {
            return List.of();
        }
        List<SysUser> users = new ArrayList<>();
        for (DsAuditor a : pool) {
            SysUser u = userMapper.selectById(a.getUserId());
            if (u != null && u.getStatus() == UserStatus.ACTIVE) {
                users.add(u);
            }
        }
        return users;
    }

    // ==================================================================
    // 废弃/删除会签：建单 + 方案 A 驳回重发 + 全票通过钩子
    // ==================================================================

    /**
     * 建废弃/删除会签工单（全票制）：会签池 = 血缘快照全部下游 owner（含提交人自己照投，
     * §6.5 废弃会签不适用「不能选自己」——审核人由血缘生成而非审核池勾选）。
     * 驳回重发（retryFromTicketId 非空，方案 A）：上一单 APPROVED 行以终态继承插行，
     * 其余 owner（含驳回者）本轮 PENDING；minApprovers = approverCount = 本轮 PENDING 人数
     * （tryFinishApproval 放行条件 approvedCount >= approverCount 天然满足）。
     */
    private Ticket insertCosignTicket(LoginUser me, MetricMaster master, String op, String title,
                                      Map<String, Object> payload, Long retryFromTicketId) {
        // 血缘快照锁定会签池：提交那一刻的下游 owner 清单
        Map<Long, Map<String, Object>> visited = new LinkedHashMap<>();
        collectPublishedDownstream(payloadMetricId(payload), visited);
        Long rootId = payloadMetricId(payload);
        visited.remove(rootId);
        LinkedHashSet<String> ownerNames = new LinkedHashSet<>();
        for (Map<String, Object> node : visited.values()) {
            if (notBlank((String) node.get("owner"))) {
                ownerNames.add(String.valueOf(node.get("owner")));
            }
        }
        // owner 姓名 → 在职账号（metric_master.owner 是姓名字符串，需解析回 user id）
        List<SysUser> ownerUsers = ownerNames.isEmpty() ? List.of()
                : userMapper.selectByNames(new ArrayList<>(ownerNames));
        Map<String, SysUser> byName = new LinkedHashMap<>();
        for (SysUser u : ownerUsers) {
            byName.put(u.getName(), u);
        }
        List<String> missing = ownerNames.stream().filter(n -> !byName.containsKey(n)).toList();
        if (!missing.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "以下下游责任人未找到在职账号，请先在台账中修正 owner：" + String.join("、", missing));
        }
        // 方案 A：读取上一单已通过名单（终态继承），仅校验归属本人且被驳回
        Map<Long, TicketApprover> inherited = retryFromTicketId == null
                ? Map.of() : loadInheritedApprovers(me, retryFromTicketId);
        if (ownerUsers.isEmpty() && inherited.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "该指标无下游也无历史通过记录，无法确定会签人");
        }
        // 审批人行：继承行（APPROVED 终态，带原 actedAt 语义）+ 新 PENDING 行
        List<TicketApprover> rows = new ArrayList<>();
        int seq = 0;
        for (Map.Entry<Long, TicketApprover> e : inherited.entrySet()) {
            rows.add(TicketApprover.builder()
                    .userId(e.getKey())
                    .userNameSnapshot(e.getValue().getUserNameSnapshot())
                    .deptNameSnapshot(e.getValue().getDeptNameSnapshot())
                    .auditorKind(AuditorKind.CALIBER)
                    .seqNo(++seq)
                    .status(ApproverStatus.APPROVED)   // 终态继承：通过是终态，不能再改主意
                    .actedAt(e.getValue().getActedAt())
                    .build());
        }
        for (SysUser u : ownerUsers) {
            boolean inheritedAlready = rows.stream()
                    .anyMatch(a -> a.getUserId().equals(u.getId()));
            if (inheritedAlready) {
                continue;   // 已在继承名单中（APPROVED 终态），不重复建行
            }
            rows.add(TicketApprover.builder()
                    .userId(u.getId())
                    .userNameSnapshot(u.getName())
                    .deptNameSnapshot(u.getDeptName())
                    .auditorKind(AuditorKind.CALIBER)
                    .seqNo(++seq)
                    .status(ApproverStatus.PENDING)
                    .build());
        }
        int pendingCount = (int) rows.stream().filter(a -> a.getStatus() == ApproverStatus.PENDING).count();
        if (pendingCount == 0) {
            throw new BizException(ErrorCode.INVALID_PARAM, "会签名单为空，无法建单");
        }
        // owner=提交人自己时照投（设计文档：按 owner 原样会签；废弃会签不适用「不能选自己」）
        payload.put("retryFromTicketId", retryFromTicketId);   // 追溯（可空）
        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.METRIC)
                .title(title)
                .reason("指标台账会签（" + op + "）")
                .status(TicketStatus.DRAFT)
                .stmtClass(StmtClass.READ_ONLY)
                .minApprovers(pendingCount)
                .requireOwner(false)
                .approverCount(pendingCount)
                .approvedCount(inherited.size())
                .rejectedCount(0)
                .opsPayload(toJson(payload))
                .createdBy(me.userId())
                .build();
        ticketMapper.insert(t);
        for (TicketApprover a : rows) {
            a.setTicketId(t.getId());
            approverMapper.insert(a);
        }
        ticketMapper.markSubmitted(t.getId());
        return t;
    }

    /** payload 取 metricId（会签工单根指标；DELETE 用 metricId、DEPRECATE 用 metricId） */
    private Long payloadMetricId(Map<String, Object> payload) {
        return longOrNull(payload.get("metricId"));
    }

    /** 废弃会签钩子：变体置废弃 + 全部版本废弃 + 下游级联废弃 + OM 占位（幂等） */
    private void applyDeprecate(Map<String, Object> payload, Ticket t) {
        Long variantId = longOrNull(payload.get("variantId"));
        if (variantId == null) {
            return;
        }
        MetricVariant variant = variantMapper.selectById(variantId);
        if (variant == null || "deprecated".equals(variant.getStatus())) {
            return;   // 幂等：变体已废弃/已删
        }
        deprecateVariant(variant);
        // 级联废弃：按执行时刻血缘现状重算（§5.3 第 5 条：审批期间新增依赖不在本次范围）
        Map<Long, Map<String, Object>> visited = new LinkedHashMap<>();
        collectPublishedDownstream(variant.getMetricId(), visited);
        visited.remove(variant.getMetricId());
        List<Long> deprecated = new ArrayList<>();
        for (Map<String, Object> node : visited.values()) {
            Long dVariantId = longOrNull(node.get("variantId"));
            MetricVariant dv = dVariantId == null ? null : variantMapper.selectById(dVariantId);
            if (dv != null && !"deprecated".equals(dv.getStatus())) {
                deprecateVariant(dv);
                deprecated.add(dv.getId());
            }
        }
        // 依赖记录清除：指向被废弃原子的依赖行删除（Q12 ①）
        int cleared = dependencyMapper.deleteByDepMetricId(payloadMetricId(payload));
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_DEPRECATE", AuditBizType.DATASOURCE,
                longOrNull(payload.get("metricId")), str(payload.get("metricName")), null, null,
                "published", "deprecated",
                "废弃会签全票通过（工单 " + t.getTicketNo() + "，级联废弃下游 " + deprecated.size() + " 个）",
                toJson(Map.of("variantId", variantId, "deprecatedVariants", deprecated,
                        "clearedDeps", cleared, "ticketNo", t.getTicketNo())), null);
        // OM 硬删（第 4 期 §5.2）：AFTER_COMMIT 硬删 omMetricName 实体（404 幂等，失败留痕补偿）
        omSyncService.scheduleDelete(variantId);
    }

    /** 删除指标钩子：软删 master + 全部变体废弃 + 下游级联废弃 + 依赖记录清除 + OM 占位（幂等） */
    private void applyDelete(Map<String, Object> payload, Ticket t) {
        Long metricId = payloadMetricId(payload);
        if (metricId == null) {
            return;
        }
        MetricMaster master = masterMapper.selectById(metricId);
        if (master == null || (master.getDeleted() != null && master.getDeleted() == 1)) {
            return;   // 幂等
        }
        // 级联废弃下游（按执行时刻血缘现状重算）
        Map<Long, Map<String, Object>> visited = new LinkedHashMap<>();
        collectPublishedDownstream(master.getId(), visited);
        visited.remove(master.getId());
        List<Long> deprecated = new ArrayList<>();
        for (Map<String, Object> node : visited.values()) {
            Long dVariantId = longOrNull(node.get("variantId"));
            MetricVariant dv = dVariantId == null ? null : variantMapper.selectById(dVariantId);
            if (dv != null && !"deprecated".equals(dv.getStatus())) {
                deprecateVariant(dv);
                deprecated.add(dv.getId());
            }
        }
        dependencyMapper.deleteByDepMetricId(master.getId());   // 引用记录清除（Q12 ①）
        masterMapper.markDeleted(master.getId(), 1, t.getCreatedBy());
        for (MetricVariant v : variantMapper.selectByMetricId(master.getId())) {
            deprecateVariant(v);
        }
        auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_DELETE", AuditBizType.DATASOURCE,
                master.getId(), master.getMetricName(), null, null,
                "在用", "已删除",
                "删除会签全票通过（工单 " + t.getTicketNo() + "，级联废弃下游 " + deprecated.size() + " 个）",
                toJson(Map.of("ticketNo", t.getTicketNo(), "deprecatedVariants", deprecated)), null);
        // OM 硬删（第 4 期 §5.2）：全部变体实体下线（AFTER_COMMIT，404 幂等，失败留痕补偿）
        for (MetricVariant v : variantMapper.selectByMetricId(master.getId())) {
            if (notBlank(v.getOmMetricName())) {
                omSyncService.scheduleDelete(v.getId());
            }
        }
    }

    /** 单变体废弃：变体置 deprecated + 全部版本废弃（幂等；指针保留指向原 active 供审计回看） */
    private void deprecateVariant(MetricVariant v) {
        variantMapper.updatePointer(v.getId(), "deprecated", v.getCurrentVersionId());
        for (MetricVersion mv : versionMapper.selectByVariantId(v.getId())) {
            if (!"deprecated".equals(mv.getStatus())) {
                versionMapper.updateStatus(mv.getId(), "deprecated");
            }
        }
    }

    /**
     * 方案 A 驳回重发：读取上一张被驳回工单的审批人行——APPROVED → 以 APPROVED 终态继承
     * （快照 + actedAt 沿用），其余（驳回者）本轮重新 PENDING。
     * 仅工单归属本人（重发权在提交人）且为 REJECTED 状态、存在已通过记录。
     */
    private Map<Long, TicketApprover> loadInheritedApprovers(LoginUser me, Long retryFromTicketId) {
        Ticket prev = ticketMapper.selectById(retryFromTicketId);
        if (prev == null || prev.getBizType() != TicketBizType.METRIC) {
            throw new BizException(ErrorCode.NOT_FOUND, "来源工单不存在：" + retryFromTicketId);
        }
        if (!me.userId().equals(prev.getCreatedBy())) {
            throw new BizException(ErrorCode.PERM_DENIED, "只有原工单提交人可以发起重审");
        }
        if (prev.getStatus() != TicketStatus.REJECTED) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "来源工单状态为「" + prev.getStatus().getDesc() + "」，只有被驳回的工单可以重发");
        }
        Map<Long, TicketApprover> inherited = new LinkedHashMap<>();
        for (TicketApprover a : approverMapper.selectByTicketId(prev.getId())) {
            if (a.getStatus() == ApproverStatus.APPROVED) {
                inherited.put(a.getUserId(), a);
            }
        }
        if (inherited.isEmpty()) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "来源工单无已通过记录，请按首次发起重新提交（工单 " + prev.getTicketNo() + "）");
        }
        return inherited;
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /** 版本快照区 ← 请求体（新建指标 / 新建变体共用；原子才落 depFields） */
    private MetricVersion versionFromRequest(MetricMaster master, MetricCreateRequest req) {
        return MetricVersion.builder()
                .expression(req == null || req.version() == null ? null : trimToNull(req.version().expression()))
                .filterCondition(req.version() == null ? null : trimToNull(req.version().filterCondition()))
                .antiCaliber(req.version() == null ? null : trimToNull(req.version().antiCaliber()))
                .sourceTable(req.version() == null ? null : trimToNull(req.version().sourceTable()))
                .dsId(req.version() == null ? null : req.version().dsId())
                .storageLocation(req.version() == null ? null : trimToNull(req.version().storageLocation()))
                .dbName(req.version() == null ? null : trimToNull(req.version().dbName()))
                .tableName(req.version() == null ? null : trimToNullLower(req.version().tableName()))
                .aggType(req.version() == null ? null : trimToNull(req.version().aggType()))
                .updateCycle(req.version() == null ? null : trimToNull(req.version().updateCycle()))
                .unit(req.version() == null ? null : trimToNull(req.version().unit()))
                .customUnit(req.version() == null ? null : trimToNull(req.version().customUnit()))
                .depFields("atomic".equals(master.getMetricType()) && req.version() != null
                        ? trimToNull(req.version().depFields()) : null)
                .bizDesc(req.version() == null ? null : trimToNull(req.version().bizDesc()))
                .metricDesc(req.version() == null ? null : trimToNull(req.version().metricDesc()))
                .changeLog(req.version() == null ? null : trimToNull(req.version().changeLog()))
                .omSynced(0)
                .cascadeType("manual")
                .createdBy(null)
                .build();
    }

    /** 校验审核人：单人审核勾 1 名、不能选自己、须在口径审核池（同构 GovMetricService.createCaliberTicket） */
    private void requireAuditor(cn.infocenter.security.LoginUser me, Long auditorUserId) {
        if (auditorUserId == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请勾选 1 名审核人（须在口径审核池中，不能选自己）");
        }
        if (auditorUserId.equals(me.userId())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "不能勾选自己作为审核人");
        }
        if (dsAuditorMapper.selectPlatformPoolMember(AuditorKind.CALIBER.name(), auditorUserId) == null) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "审核人 " + auditorUserId + " 不在口径审核池中，请联系管理员在「审核人配置」添加");
        }
    }

    /** 建 METRIC 工单（单人审核：1 名口径审核池审核人；同构 GovMetricService.createCaliberTicket） */
    private Ticket insertMetricTicket(cn.infocenter.security.LoginUser me, String op, String title,
                                      Map<String, Object> payload, List<Long> auditorUserIds) {
        List<Long> picked = auditorUserIds.stream().distinct().toList();
        if (picked.size() != 1) {
            throw new BizException(ErrorCode.INVALID_PARAM, "发布/回滚为单人审核，只能勾选 1 名审核人");
        }
        Long uid = picked.get(0);
        if (uid.equals(me.userId())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "不能勾选自己作为审核人");
        }
        if (dsAuditorMapper.selectPlatformPoolMember(AuditorKind.CALIBER.name(), uid) == null) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "审核人 " + uid + " 不在口径审核池中，请联系管理员在「审核人配置」添加");
        }
        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.METRIC)
                .dsId(null)
                .dsNameSnapshot(null)
                .title(title)
                .reason("指标台账审核（" + op + "）")
                .status(TicketStatus.DRAFT)
                .stmtClass(StmtClass.READ_ONLY)
                .minApprovers(1)
                .requireOwner(false)
                .approverCount(1)
                .approvedCount(0)
                .rejectedCount(0)
                .opsPayload(toJson(payload))
                .createdBy(me.userId())
                .build();
        ticketMapper.insert(t);
        SysUser auditor = userMapper.selectById(uid);
        approverMapper.insert(TicketApprover.builder()
                .ticketId(t.getId())
                .userId(uid)
                .userNameSnapshot(auditor == null ? null : auditor.getName())
                .deptNameSnapshot(auditor == null ? null : auditor.getDeptName())
                .auditorKind(AuditorKind.CALIBER)
                .seqNo(1)
                .status(ApproverStatus.PENDING)
                .build());
        ticketMapper.markSubmitted(t.getId());
        return t;
    }

    private String nextTicketNo() {
        String prefix = "T" + java.time.LocalDate.now().format(TICKET_NO_DATE);
        for (int attempt = 0; attempt < 5; attempt++) {
            long n = ticketMapper.selectCountByNoPrefix(prefix);
            String candidate = prefix + String.format("%06d", n + 1 + attempt);
            if (ticketMapper.selectByNo(candidate) == null) {
                return candidate;
            }
        }
        return prefix + String.format("%06d", System.nanoTime() % 1_000_000);
    }

    /**
     * 发布必填校验（契约 §11 14 项；缺失一次性报全 42201）。
     * 草稿保存只校验格式，本方法仅在 publish/apply 入口调用。
     */
    private List<String> validateForPublish(MetricVersion v, MetricMaster master, MetricVariant variant) {
        List<String> missing = new ArrayList<>();
        if (isBlank(variant.getOmMetricName())) {
            missing.add("指标英文名");
        }
        if (isBlank(v.getExpression())) missing.add("计算公式");
        if (isBlank(v.getAggType())) missing.add("聚合类型");
        if (isBlank(v.getUnit())) missing.add("计量单位");
        if (isBlank(v.getUpdateCycle())) missing.add("更新周期");
        if ("Other".equalsIgnoreCase(v.getUnit()) && isBlank(v.getCustomUnit())) {
            missing.add("自定义单位（unit=Other 时必填）");
        }
        if (notBlank(v.getUpdateCycle()) && !UPDATE_CYCLES.contains(v.getUpdateCycle())) {
            missing.add("更新周期（须为 8 种枚举之一）");
        }
        if (isBlank(v.getChangeLog())) missing.add("变更说明");
        if ("atomic".equals(master.getMetricType())) {
            if (isBlank(v.getStorageLocation())) missing.add("存储位置");
            if (isBlank(v.getTableName())) missing.add("来源表名");
            if (isBlank(v.getDepFields())) missing.add("依赖字段");
        } else if (dependencyMapper.selectByVersionId(v.getId()).isEmpty()) {
            missing.add("依赖指标（≥1 个原子指标）");
        }
        if (v.getDsId() != null) {
            requireDatasource(v.getDsId());
        }
        return missing;
    }

    private void requireDatasource(Long dsId) {
        DsDatasource ds = dsMapper.selectById(dsId);
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + dsId);
        }
    }

    private MetricMaster requireMaster(Long id) {
        MetricMaster m = masterMapper.selectById(id);
        if (m == null || (m.getDeleted() != null && m.getDeleted() == 1)) {
            throw new BizException(ErrorCode.NOT_FOUND, "指标不存在：" + id);
        }
        return m;
    }

    private MetricVariant requireVariant(Long id) {
        MetricVariant v = variantMapper.selectById(id);
        if (v == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "变体不存在：" + id);
        }
        return v;
    }

    private MetricVersion requireVersion(Long id) {
        MetricVersion v = versionMapper.selectById(id);
        if (v == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "版本不存在：" + id);
        }
        return v;
    }

    private MetricVariant requireDefaultVariant(Long metricId) {
        MetricVariant v = variantMapper.selectByMetricTag(metricId, "default");
        if (v == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "变体不存在（tag=default）：" + metricId);
        }
        return v;
    }

    /** 某变体当前是否有草稿（幂等 edit 用） */
    private MetricVersion latestDraft(Long variantId) {
        for (MetricVersion mv : versionMapper.selectByVariantId(variantId)) {
            if ("draft".equals(mv.getStatus())) {
                return mv;
            }
        }
        return null;
    }

    /** 变体内下一个版本号（max+1；变体无版本时从 1 起） */
    private int nextVersion(Long variantId) {
        Integer max = versionMapper.selectMaxVersion(variantId);
        return (max == null ? 0 : max) + 1;
    }

    /** 按 id 取版本号（payload 快照展示用；不存在返回 null） */
    private MetricVersion versionOf(Long versionId) {
        return versionId == null ? null : versionMapper.selectById(versionId);
    }

    /**
     * 依赖整体替换（编辑草稿专用，契约 §4：依赖随版本草稿管理，无独立 CRUD 接口）：
     * 先 deleteByVersionId 再按入参重插；dep_version_id 钉各原子变体「当前 active」
     * （不变式 §4.1：选择只能选最新，发布时钉扎校验兜底两头堵）。
     * 校验：变体存在、有 active、master 为 atomic、同原子指标去重
     * （uk_dep = (metric_version_id, dep_metric_id)，同原子双 tag 变体会撞唯一键）。
     * 保存时不强制 ≥1（草稿允许半成品），发布校验兜底。
     */
    private void replaceDependencies(Long versionId, List<DepRef> refs) {
        Map<Long, MetricVariant> byMetricId = new LinkedHashMap<>();   // key = depMetricId（对齐 uk_dep）
        for (DepRef ref : refs) {
            if (ref == null || ref.variantId() == null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "dependencies 元素缺 variantId");
            }
            MetricVariant depVariant = variantMapper.selectById(ref.variantId());
            if (depVariant == null || depVariant.getCurrentVersionId() == null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "依赖变体不存在或无 active 版本：" + ref.variantId());
            }
            MetricMaster depMaster = requireMaster(depVariant.getMetricId());
            if (!"atomic".equals(depMaster.getMetricType())) {
                throw new BizException(ErrorCode.INVALID_PARAM, "依赖候选只能是原子指标");
            }
            if (byMetricId.putIfAbsent(depMaster.getId(), depVariant) != null) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "同一原子指标只能选一个变体作为依赖：" + depMaster.getMetricName());
            }
        }
        dependencyMapper.deleteByVersionId(versionId);
        for (MetricVariant dep : byMetricId.values()) {
            dependencyMapper.insert(MetricDependency.builder()
                    .metricVersionId(versionId)
                    .depMetricId(dep.getMetricId())
                    .depVersionId(dep.getCurrentVersionId())   // 钉当前 active（§4.1）
                    .build());
        }
    }

    /**
     * 依赖钉扎校验（契约 §4.1 / 设计文档 §4.4）：草稿每条依赖的 pin 必须 ≡ 该原子变体当前 active。
     * 变体从 pin 的版本行反查（metric_dependency 未存 variant_id，version.variant_id 恒定可用）。
     * 不一致 → 收集冲突文案（一次报全所有过期依赖），由调用方抛 40912。
     */
    private List<String> pinConflicts(Long versionId) {
        List<String> conflicts = new ArrayList<>();
        for (MetricDependency dep : dependencyMapper.selectByVersionId(versionId)) {
            MetricVersion pinned = versionMapper.selectById(dep.getDepVersionId());
            if (pinned == null) {
                conflicts.add("依赖行悬空（原子指标 id=" + dep.getDepMetricId() + "），请重新编辑草稿保存");
                continue;
            }
            MetricVariant depVariant = variantMapper.selectById(pinned.getVariantId());
            if (depVariant == null || depVariant.getCurrentVersionId() == null) {
                continue;   // 上游已无 active（废弃等），留给发布校验/级联期处理
            }
            if (!dep.getDepVersionId().equals(depVariant.getCurrentVersionId())) {
                MetricMaster dm = masterMapper.selectById(dep.getDepMetricId());
                MetricVersion latest = versionMapper.selectById(depVariant.getCurrentVersionId());
                conflicts.add("上游 " + (dm == null ? dep.getDepMetricId() : dm.getMetricName())
                        + " 已升级到 v" + (latest == null ? "?" : latest.getVersion())
                        + "，请确认跟随新版后重提交");
            }
        }
        return conflicts;
    }

    /**
     * 待补全字段清单（契约 §11 14 项，列表/详情展示用）。
     * 原子：英文名/公式/聚合/单位/周期/存储位置/表名/依赖字段；派生衍生：英文名/公式/聚合/单位/周期/依赖≥1。
     */
    private List<String> pendingFieldsOf(MetricMaster master, List<MetricVariant> variants) {
        // 多变体时取「任一变体的 active 版本」做代表（第 1 期实际只有 default 一个）
        for (MetricVariant v : variants) {
            if (v.getCurrentVersionId() == null) {
                continue;
            }
            MetricVersion active = versionMapper.selectById(v.getCurrentVersionId());
            if (active == null) {
                continue;
            }
            List<String> missing = validateForPublish(active, master, v);
            return missing;   // 展示口径：返回完整 validate 清单（含 changeLog 等发布必填）
        }
        // 无 active：只列创建即必填外的最小集提示
        return List.of();
    }

    /** 待补全字段清单（单变体便捷重载） */
    private List<String> pendingFieldsOf(MetricMaster master) {
        return pendingFieldsOf(master, variantMapper.selectByMetricId(master.getId()));
    }

    /** 草稿冻结判定：存在 PENDING 的 METRIC 工单引用该版本 → 40911（契约 §3.2/§6.5 第 7 条） */
    private void requireDraftNotLocked(Long versionId) {
        List<Ticket> pending = ticketMapper.selectPendingByPayloadVersion(
                TicketBizType.METRIC.name(), versionId);
        if (!pending.isEmpty()) {
            throw new BizException(ErrorCode.DRAFT_LOCKED,
                    "该草稿正在审核中（工单 " + pending.get(0).getTicketNo() + "），驳回后可再编辑");
        }
    }

    /** 快照区字段中文名（缺失清单 / diff 共用）——定义见类头常量区，此处仅注释占位 */

    private static Object snapshotValue(MetricVersion v, String field) {
        return switch (field) {
            case "expression" -> v.getExpression();
            case "filterCondition" -> v.getFilterCondition();
            case "antiCaliber" -> v.getAntiCaliber();
            case "domain" -> v.getDomain();
            case "dsId" -> v.getDsId();
            case "storageLocation" -> v.getStorageLocation();
            case "dbName" -> v.getDbName();
            case "tableName" -> v.getTableName();
            case "aggType" -> v.getAggType();
            case "updateCycle" -> v.getUpdateCycle();
            case "unit" -> v.getUnit();
            case "customUnit" -> v.getCustomUnit();
            case "depFields" -> v.getDepFields();
            default -> null;
        };
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.contains(needle);
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String trimToNullLower(String s) {
        return s == null || s.isBlank() ? null : s.trim().toLowerCase();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** 空白串 → null（列表过滤参数归一化） */
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static Long longOrNull(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static OperatorRole operatorRoleOf(LoginUser user) {
        if (user.hasPerm(cn.infocenter.security.ClientPerms.USERMGR)
                || user.hasPerm(cn.infocenter.security.ClientPerms.CFG)) {
            return OperatorRole.ADMIN;
        }
        if (user.hasPerm(cn.infocenter.security.ClientPerms.APPROVE)) {
            return OperatorRole.AUDITOR;
        }
        return OperatorRole.USER;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readPayload(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }
}
