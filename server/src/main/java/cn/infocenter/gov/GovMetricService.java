package cn.infocenter.gov;

import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsAuditor;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.GovMetric;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.entity.TicketApprover;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.ApproverStatus;
import cn.infocenter.domain.enums.AuditorKind;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.domain.enums.StmtClass;
import cn.infocenter.domain.enums.TicketBizType;
import cn.infocenter.domain.enums.TicketStatus;
import cn.infocenter.domain.enums.UserStatus;
import cn.infocenter.mapper.DsAuditorMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.GovMetricMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.mapper.TicketApproverMapper;
import cn.infocenter.mapper.TicketMapper;
import cn.infocenter.security.LoginUser;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 指标口径台账服务（需求 11 · 口径审计，V15）。
 *
 * <p>一条线语义（用户拍板口径）：
 * <ol>
 *   <li>同事务：写 {@code gov_metric} + 写 {@code audit_change_log}（字段级前后值）——权威留痕，永不因 OM 失败回滚；</li>
 *   <li>事务提交后（AFTER_COMMIT）：单线程异步推送 OM（新增 = POST 创建；修改 = OM 硬删旧实体 + 重新插入 del+insert），结果回写 synced_to_om；</li>
 *   <li>前端列表「同步状态」列轮询展示：未同步(0) / 上传中(2) / 已同步(1) / 失败(3，可重推)。</li>
 * </ol>
 *
 * <p><b>状态推送策略（2026-12-09 拍板）</b>：draft 不推（恒「未同步」）；
 * deprecated 落库后从 OM 硬删（下线）；仅 active 推送/重推。
 *
 * <p>OM 未配置或推送开关未打开（infocenter.om.push-enabled=false）时推送静默跳过——台账功能独立可用。
 */
@Service
public class GovMetricService {

    private static final Logger log = LoggerFactory.getLogger(GovMetricService.class);
    private static final java.time.format.DateTimeFormatter TICKET_NO_DATE = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");

    /**
     * OM 推送二级开关（2026-12-09 启用推送，配置 {@code infocenter.om.push-enabled}，
     * 默认 false；env {@code INFOCENTER_OM_PUSH_ENABLED}）。
     *
     * <p>启用条件 = host/token 已配（{@code pushService.isEnabled()}）+ 本开关 true。
     * 推送链路（schedulePush / deleteFromOm 调用点）随开关即时生效，无需改代码。
     * <b>状态策略</b>：draft 不推（恒「未同步」）、deprecated 落库后从 OM 硬删、
     * 仅 active 且未同步/失败态可 resync（见 applyApprovedTicket / resync）。
     */
    private final boolean omPushEnabled;

    /** 指标英文名合法字符（OM Metric.name 字符集白名单；与参考项目 fds.xxx / center.xxx 短码一致） */
    private static final java.util.regex.Pattern OM_NAME_PATTERN = java.util.regex.Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,198}$");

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
    private final cn.infocenter.mapper.DsAuditorMapper dsAuditorMapper;
    private final cn.infocenter.mapper.TicketMapper ticketMapper;
    private final cn.infocenter.mapper.TicketApproverMapper approverMapper;
    private final cn.infocenter.mapper.SysUserMapper userMapper;
    private final cn.infocenter.ticket.TicketService ticketService;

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
                            ObjectMapper objectMapper,
                            cn.infocenter.config.InfocenterProperties properties,
                            cn.infocenter.mapper.DsAuditorMapper dsAuditorMapper,
                            cn.infocenter.mapper.TicketMapper ticketMapper,
                            cn.infocenter.mapper.TicketApproverMapper approverMapper,
                            cn.infocenter.mapper.SysUserMapper userMapper,
                            cn.infocenter.ticket.TicketService ticketService) {
        this.govMetricMapper = govMetricMapper;
        this.dsMapper = dsMapper;
        this.auditService = auditService;
        this.pushService = pushService;
        this.objectMapper = objectMapper;
        this.omPushEnabled = properties.getOm().isPushEnabled();
        this.dsAuditorMapper = dsAuditorMapper;
        this.ticketMapper = ticketMapper;
        this.approverMapper = approverMapper;
        this.userMapper = userMapper;
        this.ticketService = ticketService;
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

    /**
     * 口径审核人候选（V16）：平台级口径审核池（ds_id=0, kind=CALIBER, is_active=1）
     * 的在职在用成员，供提交审核工单时勾选（与 OpsAuditService.listOpsAuditors 同构）。
     */
    public List<SysUser> listCaliberAuditors() {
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
    // §2 写操作一律交叉审核（V16）：新增 / 修改 / 删除都建 biz_type='CALIBER' 工单，
    //     会签全通过后由 {@link #applyApprovedChange} 自动落库 + 留审计 + 异步推 OM。
    //     governance 权限只控制提交资格，不等于免审。
    // ==================================================================

    /** 提交「新增指标」审核工单 */
    @Transactional
    public TicketView applyCreate(LoginUser me, GovMetric req, List<Long> auditorUserIds) {
        if (req == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标内容不能为空（请求体需为 {metric:{...}, auditorUserIds:[]}）");
        }
        validate(req, null);
        if (govMetricMapper.selectByName(req.getMetricName().trim()) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标已存在：" + req.getMetricName().trim());
        }
        // V23：om_metric_name 是 UK —— 提前给出可读提示，避免落库时撞唯一键变 500
        String omName = trimToNull(req.getOmMetricName());
        if (omName != null && govMetricMapper.selectByOmName(omName) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标英文名已存在：" + omName);
        }
        GovMetric normalized = normalize(req, null);
        return createCaliberTicket(me, "CREATE", null, normalized, auditorUserIds);
    }

    /** 提交「修改指标」审核工单（快照含修改后全量值） */
    @Transactional
    public TicketView applyUpdate(LoginUser me, Long id, GovMetric req, List<Long> auditorUserIds) {
        GovMetric before = requireRow(id);
        if (req == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标内容不能为空（请求体需为 {metric:{...}, auditorUserIds:[]}）");
        }
        validate(req, id);
        GovMetric byName = govMetricMapper.selectByName(req.getMetricName().trim());
        if (byName != null && !byName.getId().equals(id)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "指标已存在：" + req.getMetricName().trim());
        }
        // V23：英文名 UK 同样要提前判重（排除自身）
        String omName = trimToNull(req.getOmMetricName());
        if (omName != null) {
            GovMetric byOmName = govMetricMapper.selectByOmName(omName);
            if (byOmName != null && !byOmName.getId().equals(id)) {
                throw new BizException(ErrorCode.INVALID_PARAM, "指标英文名已存在：" + omName);
            }
        }
        GovMetric normalized = normalize(req, id);
        return createCaliberTicket(me, "UPDATE", before, normalized, auditorUserIds);
    }

    /** 提交「删除指标」审核工单（快照 = 当前值） */
    @Transactional
    public TicketView applyDelete(LoginUser me, Long id, List<Long> auditorUserIds) {
        GovMetric before = requireRow(id);
        return createCaliberTicket(me, "DELETE", before, before, auditorUserIds);
    }

    /**
     * 建 CALIBER 审核工单。
     *
     * <p>审核人须全部在平台级口径审核池（ds_id=0, kind=CALIBER, is_active=1）；
     * 通过后由 {@link #applyApprovedChange} 自动落库（见 applyPayload）。
     */
    private TicketView createCaliberTicket(LoginUser me, String op, GovMetric before, GovMetric target,
                                           List<Long> auditorUserIds) {
        if (auditorUserIds == null || auditorUserIds.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请至少勾选 1 名审核人（须在口径审核池中）");
        }
        List<Long> picked = auditorUserIds.stream().distinct().toList();
        for (Long uid : picked) {
            if (uid.equals(me.userId())) {
                throw new BizException(ErrorCode.INVALID_PARAM, "不能勾选自己作为审核人");
            }
            if (dsAuditorMapper.selectPlatformPoolMember(AuditorKind.CALIBER.name(), uid) == null) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "审核人 " + uid + " 不在口径审核池中，请联系管理员在「审核人配置」添加");
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("op", op);
        payload.put("metricId", target.getId());
        payload.put("metricName", target.getMetricName());
        // before / deleteSnapshot 用**全量**快照：审计页要做字段级「变更前 → 变更后」对比，
        // 只存 extraOf 的 12 个摘要字段会让「指标名称 / 库表 / 存储位置」等显示成「—」，
        // 看起来像新增而不是修改（V21 起改为全量；历史工单仍只有摘要）
        payload.put("before", before == null ? null : fullSnapshot(before));
        payload.put("after", op.equals("DELETE") ? null : extraOf(target));
        if (op.equals("DELETE")) {
            payload.put("deleteSnapshot", fullSnapshot(target));   // 删除时完整快照（含 OM id）
        }
        // 新增/修改：完整目标值快照（落库需要全部字段）
        if (!op.equals("DELETE")) {
            payload.put("target", fullSnapshot(target));
        }

        String title = switch (op) {
            case "CREATE" -> "口径审核：新增指标「" + target.getMetricName() + "」";
            case "UPDATE" -> "口径审核：修改指标「" + target.getMetricName() + "」";
            default -> "口径审核：删除指标「" + target.getMetricName() + "」";
        };

        Ticket t = Ticket.builder()
                .ticketNo(nextTicketNo())
                .bizType(TicketBizType.CALIBER)
                .dsId(target.getDsId())
                .dsNameSnapshot(null)
                .title(title)
                .reason("指标口径交叉审核（" + op + "）")
                .status(TicketStatus.DRAFT)
                .stmtClass(StmtClass.READ_ONLY)
                .minApprovers(1)
                .requireOwner(false)
                .approverCount(picked.size())
                .approvedCount(0)
                .rejectedCount(0)
                .opsPayload(toJson(payload))
                .createdBy(me.userId())
                .build();
        ticketMapper.insert(t);

        Map<Long, SysUser> userMap = loadUsers(picked);
        int seq = 0;
        for (Long uid : picked) {
            seq++;
            SysUser u = userMap.get(uid);
            approverMapper.insert(TicketApprover.builder()
                    .ticketId(t.getId())
                    .userId(uid)
                    .userNameSnapshot(u == null ? null : u.getName())
                    .deptNameSnapshot(u == null ? null : u.getDeptName())
                    .auditorKind(AuditorKind.CALIBER)
                    .seqNo(seq)
                    .status(ApproverStatus.PENDING)
                    .build());
        }
        ticketMapper.markSubmitted(t.getId());

        Ticket fresh = ticketMapper.selectById(t.getId());
        auditService.recordTicket(fresh, AuditAction.SUBMIT,
                TicketStatus.DRAFT, TicketStatus.PENDING,
                me.userId(), me.name(), me.deptName(), operatorRoleOf(me),
                title + "，勾选 " + picked.size() + " 名口径审核人");
        return toView(fresh);
    }

    /**
     * CALIBER 工单会签全通过（TicketService.tryFinishApproval 钩子）：
     * 按 payload 自动落库 / 删除 + 触发 OM 推送 + 留审计。幂等。
     */
    @Transactional
    public void applyApprovedTicket(Ticket t) {
        if (t == null || t.getBizType() != TicketBizType.CALIBER) {
            return;
        }
        Map<String, Object> payload = readPayload(t.getOpsPayload());
        String op = String.valueOf(payload.get("op"));
        Long metricId = payload.get("metricId") == null ? null : Long.valueOf(String.valueOf(payload.get("metricId")));
        LoginUser system = null; // 落库操作记审计时以工单提交人身份（快照）呈现
        Map<String, Object> targetMap = (Map<String, Object>) payload.get("target");

        switch (op) {
            case "CREATE" -> {
                if (targetMap == null) return;
                GovMetric row = fromSnapshot(targetMap);
                if (govMetricMapper.selectByName(row.getMetricName()) != null) {
                    return; // 幂等：已存在（重复触发）跳过
                }
                govMetricMapper.insert(row);
                // ⚠️ recordConfig 参数顺序：…, fromValue, toValue, detail, extra, operator
                // detail 必须在 extra 之前；把文案写成 extra 会被 JSON 列拒掉（整条审计丢）
                auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_CREATE", AuditBizType.DATASOURCE,
                        row.getId(), row.getMetricName(), row.getDsId(), null,
                        null, row.getStatus(),
                        "口径审核通过（工单 " + t.getTicketNo() + "），自动落库：" + toJson(extraOf(row)), null, null);
                // 状态策略：draft 不推 OM（恒「未同步」），active 才异步推送
                if (omPushEnabled && "active".equals(row.getStatus())) {
                    schedulePush(row.getId());
                }
            }
            case "UPDATE" -> {
                if (targetMap == null || metricId == null) return;
                GovMetric before = govMetricMapper.selectById(metricId);
                if (before == null) {
                    return; // 已被删，跳过
                }
                GovMetric row = fromSnapshot(targetMap);
                row.setId(metricId); // UPDATE ... WHERE id = #{id} 需要主键
                govMetricMapper.update(row);
                auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_CHANGE", AuditBizType.DATASOURCE,
                        metricId, row.getMetricName(), row.getDsId(), null,
                        before.getStatus(), row.getStatus(),
                        "口径审核通过（工单 " + t.getTicketNo() + "），自动更新：{from="
                                + toJson(extraOf(before)) + ", to=" + toJson(extraOf(row)) + "}", null, null);
                if (omPushEnabled) {
                    // 状态策略：改废弃 = OM 下线（硬删，404 幂等）；
                    // 修改 = OM 硬删旧实体 + 重新插入最新版本（del + insert，2026-12-14 拍板）；
                    // 其他（draft）不推 OM。
                    if ("deprecated".equals(row.getStatus())) {
                        scheduleDeleteFromOm(metricId);
                    } else if ("active".equals(row.getStatus())) {
                        scheduleReplaceInOm(metricId, before);
                    }
                }
            }
            case "DELETE" -> {
                if (metricId == null) return;
                GovMetric before = govMetricMapper.selectById(metricId);
                if (before == null) {
                    return; // 幂等：已删
                }
                govMetricMapper.deleteById(metricId);
                auditService.recordConfig(AuditCategory.DATASOURCE, "METRIC_DELETE", AuditBizType.DATASOURCE,
                        metricId, before.getMetricName(), before.getDsId(), null,
                        before.getStatus(), "DELETED",
                        "口径审核通过（工单 " + t.getTicketNo() + "），自动删除：" + toJson(extraOf(before)), null, null);
                // OM 侧删除也异步（失败不影响台账；可经 resync 思路后续补删）
                if (omPushEnabled && pushService.isEnabled()) {
                    try {
                        pushService.deleteFromOm(before);
                    } catch (Exception e) {
                        log.warn("[CALIBER] OM 删除失败（指标 {}）：{}", before.getMetricName(), e.getMessage());
                    }
                }
            }
            default -> { /* 未知操作不落库 */ }
        }
    }

    /**
     * 手动重推（仅 {@code status=active} 且 synced_to_om∈{0 未同步, 3 失败} 可用）。
     *
     * <p>状态策略：draft 恒不推送（提示草稿不推送）；deprecated 已从 OM 下线，
     * 无可重推的实体（提示废弃口径不下发 OM）。
     */
    @Transactional
    public void resync(LoginUser me, Long id) {
        GovMetric row = requireRow(id);
        if (!omPushEnabled || !pushService.isEnabled()) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "OM 同步功能未启用（需配置 INFOCENTER_OM_HOST/TOKEN 并打开 INFOCENTER_OM_PUSH_ENABLED），指标当前以本地台账为准");
        }
        if ("draft".equals(row.getStatus())) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "草稿指标不推送 OpenMetadata，转 active 后自动同步");
        }
        if ("deprecated".equals(row.getStatus())) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "已废弃指标不再推送（OM 侧已下线），如需恢复请改回 active 后重推");
        }
        // 契约：可用条件 active 且 synced_to_om ∈ {0 未同步, 3 失败}。
        // 上传中/已同步再点重推只会重复打 OM，直接拒绝。
        Integer sync = row.getSyncedToOm();
        if (sync != null && sync != GovMetric.SYNC_PENDING && sync != GovMetric.SYNC_FAILED) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "当前同步状态为「" + syncText(sync) + "」，无需重推（仅未同步/失败可重推）");
        }
        // 事务内先置「上传中」：接口返回时前端立即看到 2；真正推送在提交后异步执行。
        // 该方法必须带 @Transactional —— schedulePush 依赖事务同步回调（AFTER_COMMIT）。
        govMetricMapper.updateSyncStatus(id, GovMetric.SYNC_PUSHING,
                row.getOmMetricId(), row.getOmMetricFqn(), null);
        auditService.recordConfig(cn.infocenter.domain.enums.AuditCategory.DATASOURCE,
                "METRIC_CHANGE", cn.infocenter.domain.enums.AuditBizType.DATASOURCE,
                row.getId(), row.getMetricName(), row.getDsId(), null,
                String.valueOf(row.getSyncedToOm()), String.valueOf(GovMetric.SYNC_PUSHING),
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
        Runnable task = () -> {
            try {
                GovMetric m = govMetricMapper.selectById(id);
                if (m != null) {
                    pushService.push(m);
                }
            } catch (Exception e) {
                log.warn("[OM PUSH] 指标 id={} 推送任务异常：{}", id, e.getMessage());
            }
        };
        // 没有活动事务时（如被非事务方法直接调用）立即异步执行，
        // 否则 registerSynchronization 会抛 IllegalStateException。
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

    /**
     * 事务提交后异步替换 OM 实体（修改场景：del + insert）。
     *
     * <p>OM 的 POST /api/v1/metrics 是创建语义（同名 409），不能用 POST 做更新。
     * 拍板契约：修改口径 = OM 硬删旧实体（按旧 om_metric_id / 旧英文名回查）+
     * 以最新台账值重新 create（push 内部自带 409 撞名兜底，并回写 synced_to_om）。
     */
    private void scheduleReplaceInOm(Long id, GovMetric old) {
        if (!pushService.isEnabled()) {
            return;
        }
        Runnable task = () -> {
            try {
                // 1) 删旧实体（失败不阻断重插；重插自带的同名冲突兜底会再试一次）
                if (old != null) {
                    try {
                        pushService.deleteFromOm(old);
                    } catch (Exception e) {
                        log.warn("[OM REPLACE] 指标 id={} 旧实体删除失败，继续尝试重插：{}", id, e.getMessage());
                    }
                }
                // 2) 以最新台账值重新插入
                GovMetric fresh = govMetricMapper.selectById(id);
                if (fresh != null) {
                    pushService.push(fresh);
                }
            } catch (Exception e) {
                log.warn("[OM REPLACE] 指标 id={} 替换任务异常：{}", id, e.getMessage());
            }
        };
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

    /**
     * 事务提交后异步从 OM 硬删（改废弃 / 删除场景；失败仅记日志，不影响台账落库）。
     * 删除成功 / 404 幂等后把 synced_to_om 置回「未同步」——deprecated 行恒「未同步」是预期展示。
     */
    private void scheduleDeleteFromOm(Long id) {
        if (!pushService.isEnabled()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                pushExecutor.submit(() -> {
                    try {
                        GovMetric m = govMetricMapper.selectById(id);
                        if (m == null) {
                            return; // 已被物理删（DELETE 工单），OM 删除由 DELETE 分支处理
                        }
                        pushService.deleteFromOm(m);
                        govMetricMapper.updateSyncStatus(m.getId(), GovMetric.SYNC_PENDING, null, null,
                                "已废弃，OM 侧已下线");
                    } catch (Exception e) {
                        log.warn("[OM DELETE] 指标 id={} 删除任务异常：{}", id, e.getMessage());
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
        // 指标英文名（V23）：选填，但填了必须合法——推送 OM 时做 Metric.name，
        // OM 实体名拒收中文/特殊字符（真环境实测 400），提交时就拦下避免推送阶段才发现
        if (m.getOmMetricName() != null && !m.getOmMetricName().isBlank()) {
            String omName = m.getOmMetricName().trim();
            if (!OM_NAME_PATTERN.matcher(omName).matches()) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "指标英文名只能以字母开头，含字母/数字/下划线（同步 OM 用），当前值非法：" + omName);
            }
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

    private static String syncText(int sync) {
        return switch (sync) {
            case GovMetric.SYNC_PENDING -> "未同步";
            case GovMetric.SYNC_PUSHING -> "上传中";
            case GovMetric.SYNC_OK -> "已同步";
            case GovMetric.SYNC_FAILED -> "失败";
            default -> String.valueOf(sync);
        };
    }

    /** 提交前归一化：表名小写、指标名 trim、状态缺省 draft */
    private GovMetric normalize(GovMetric req, Long selfId) {
        return new GovMetric(
                selfId,
                req.getMetricName().trim(),
                trimToNull(req.getOmMetricName()),
                trimToNull(req.getBusinessAbbr()),
                trimToNull(req.getMetricDesc()),
                trimToNull(req.getBizDesc()),
                req.getDsId(),
                trimToNull(req.getDbName()),
                trimToNullLower(req.getTableName()),
                trimToNull(req.getStorageLocation()),
                trimToNull(req.getMetricType()),
                trimToNull(req.getAggType()),
                trimToNull(req.getUnit()),
                trimToNull(req.getCustomUnit()),
                trimToNull(req.getUpdateCycle()),
                req.getStatus() == null || req.getStatus().isBlank() ? "draft" : req.getStatus().trim(),
                trimToNull(req.getOwner()),
                trimToNull(req.getDomain()),
                trimToNull(req.getScene()),
                trimToNull(req.getAnalysisDims()),
                trimToNull(req.getExpression()),
                trimToNull(req.getFilterCondition()),
                trimToNull(req.getSourceTable()),
                trimToNull(req.getDepFields()),
                trimToNull(req.getAntiCaliber()),
                null, null, GovMetric.SYNC_PENDING, null, null,
                null, null, null);
    }

    /** 完整目标值快照（工单 payload 用：通过后据此自动落库） */
    private Map<String, Object> fullSnapshot(GovMetric m) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("metricName", m.getMetricName());
        map.put("omMetricName", m.getOmMetricName());
        map.put("businessAbbr", m.getBusinessAbbr());
        map.put("metricDesc", m.getMetricDesc());
        map.put("bizDesc", m.getBizDesc());
        map.put("dsId", m.getDsId());
        map.put("dbName", m.getDbName());
        map.put("tableName", m.getTableName());
        map.put("storageLocation", m.getStorageLocation());
        map.put("metricType", m.getMetricType());
        map.put("aggType", m.getAggType());
        map.put("unit", m.getUnit());
        map.put("customUnit", m.getCustomUnit());
        map.put("updateCycle", m.getUpdateCycle());
        map.put("status", m.getStatus());
        map.put("owner", m.getOwner());
        map.put("domain", m.getDomain());
        map.put("scene", m.getScene());
        map.put("analysisDims", m.getAnalysisDims());
        map.put("expression", m.getExpression());
        map.put("filterCondition", m.getFilterCondition());
        map.put("sourceTable", m.getSourceTable());
        map.put("depFields", m.getDepFields());
        map.put("antiCaliber", m.getAntiCaliber());
        map.put("omMetricFqn", m.getOmMetricFqn());
        map.put("omMetricId", m.getOmMetricId());
        return map;
    }

    /** payload 快照 → 实体（自动落库用；id 之外全部字段） */
    @SuppressWarnings("unchecked")
    private GovMetric fromSnapshot(Map<String, Object> map) {
        Long id = null;
        // UPDATE 场景：metricId 由 payload 单独携带，fromSnapshot 不负责 id
        return new GovMetric(
                id,
                str(map.get("metricName")),
                str(map.get("omMetricName")),
                str(map.get("businessAbbr")),
                str(map.get("metricDesc")),
                str(map.get("bizDesc")),
                longOrNull(map.get("dsId")),
                str(map.get("dbName")),
                str(map.get("tableName")),
                str(map.get("storageLocation")),
                str(map.get("metricType")),
                str(map.get("aggType")),
                str(map.get("unit")),
                str(map.get("customUnit")),
                str(map.get("updateCycle")),
                str(map.get("status")),
                str(map.get("owner")),
                str(map.get("domain")),
                str(map.get("scene")),
                str(map.get("analysisDims")),
                str(map.get("expression")),
                str(map.get("filterCondition")),
                str(map.get("sourceTable")),
                str(map.get("depFields")),
                str(map.get("antiCaliber")),
                str(map.get("omMetricFqn")),
                str(map.get("omMetricId")),
                GovMetric.SYNC_PENDING, null, null,
                null, null, null);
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

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String trimToNullLower(String s) {
        return s == null || s.isBlank() ? null : s.trim().toLowerCase();
    }

    // ------------------------------------------------------------------
    // 工单基建（与 TicketService/OpsAuditService 同构，本服务自持最小实现）
    // ------------------------------------------------------------------

    private String nextTicketNo() {
        String prefix = "T" + java.time.LocalDate.now().format(TICKET_NO_DATE);
        for (int attempt = 0; attempt < 5; attempt++) {
            long n = ticketMapper.selectCountByNoPrefix(prefix);
            String candidate = prefix + String.format("%06d", n + 1 + attempt);
            if (ticketMapper.selectByNo(candidate) == null) {
                return candidate;
            }
        }
        // 极端并发兜底：纳秒后缀
        return prefix + String.format("%06d", System.nanoTime() % 1_000_000);
    }

    private cn.infocenter.ticket.dto.TicketDtos.TicketView toView(Ticket t) {
        return ticketService.toViewPublic(t);
    }

    private Map<Long, SysUser> loadUsers(List<Long> ids) {
        Map<Long, SysUser> map = new LinkedHashMap<>();
        for (Long uid : ids) {
            map.put(uid, userMapper.selectById(uid));
        }
        return map;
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
        map.put("bizDesc", m.getBizDesc());
        map.put("analysisDims", m.getAnalysisDims());
        map.put("sourceTable", m.getSourceTable());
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
