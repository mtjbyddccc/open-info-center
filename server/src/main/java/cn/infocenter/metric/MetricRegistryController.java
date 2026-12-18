package cn.infocenter.metric;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.metric.MetricDtos.MetricCreateRequest;
import cn.infocenter.metric.MetricDtos.MetricMasterUpdateRequest;
import cn.infocenter.metric.MetricDtos.MetricVersionUpdateRequest;
import cn.infocenter.metric.MetricDtos.PublishApplyRequest;
import cn.infocenter.metric.MetricDtos.RollbackApplyRequest;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import cn.infocenter.metric.MetricDtos.DeprecateApplyRequest;
import cn.infocenter.metric.MetricDtos.DeleteApplyRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 指标台账（契约 {@code server/api/07-metric-registry.md} V1.0 · 第 1 期）。
 *
 * <p>权限点 {@code governance}；前缀 {@code /api/v1/metric-registry}。
 * 发布/回滚走单人审核工单（biz_type=METRIC，口径审核池勾 1 名、不能选自己），
 * 审批通过由 {@link MetricRegistryService#applyApprovedTicket} 事务内发布。
 *
 * <p>OM 同步（第 4 期）：发布/回滚/级联/废弃/删除钩子 AFTER_COMMIT 推送
 * （{@code MetricOmSyncService}，更新为主）；运维接口 om-resync / om-logs。
 */
@RestController
@RequestMapping("/api/v1/metric-registry")
@RequiresPerm(ClientPerms.GOVERNANCE)
public class MetricRegistryController {

    private final MetricRegistryService service;

    public MetricRegistryController(MetricRegistryService service) {
        this.service = service;
    }

    // ------------------------------------------------------------------
    // 指标
    // ------------------------------------------------------------------

    /** 分页列表（keyword/metricType/domain/owner/status/pendingOnly 过滤） */
    @GetMapping("/metrics")
    public ApiResponse<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String metricType,
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean pendingOnly,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.list(metricType, domain, owner, status, keyword, pendingOnly, page, size));
    }

    /** 新建指标（一次建三层 master + variant + version v1 草稿，无审核） */
    @PostMapping("/metrics")
    public ApiResponse<Map<String, Long>> create(@RequestBody MetricCreateRequest req) {
        return ApiResponse.ok(service.create(me(), req));
    }

    /** 指标详情（master + 各变体 active 概要 + pendingFields） */
    @GetMapping("/metrics/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable Long id) {
        return ApiResponse.ok(service.detail(id));
    }

    /** 更新非版本触发字段（businessAbbr/owner/scene/analysisDims 原地，不升版） */
    @PutMapping("/metrics/{id}")
    public ApiResponse<Void> updateMaster(@PathVariable Long id, @RequestBody MetricMasterUpdateRequest req) {
        service.updateMaster(me(), id, req);
        return ApiResponse.ok(null);
    }

    /** 上游原子（当前 active 版本的全部依赖） */
    @GetMapping("/metrics/{id}/upstream")
    public ApiResponse<List<Map<String, Object>>> upstream(@PathVariable Long id) {
        return ApiResponse.ok(service.upstream(id));
    }

    /** 下游（依赖反查递归，含各跳指标与依赖路径；一期内存遍历） */
    @GetMapping("/metrics/{id}/downstream")
    public ApiResponse<List<Map<String, Object>>> downstream(@PathVariable Long id) {
        return ApiResponse.ok(service.downstream(id));
    }

    /** 新建变体（tag + omMetricName + 首版快照 → v1 草稿） */
    @PostMapping("/metrics/{id}/variants")
    public ApiResponse<Map<String, Object>> createVariant(@PathVariable Long id, @RequestBody MetricCreateRequest req) {
        return ApiResponse.ok(service.createVariant(me(), id, req));
    }

    // ------------------------------------------------------------------
    // 依赖候选与抽屉
    // ------------------------------------------------------------------

    /** 依赖下拉候选：atomic 且有 active 变体（tag 仅过滤展示不参与匹配） */
    @GetMapping("/atoms")
    public ApiResponse<List<Map<String, Object>>> atoms(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String tag) {
        return ApiResponse.ok(service.atoms(keyword, tag));
    }

    /** 依赖 chip 抽屉：原子变体 active 版本的口径全文 */
    @GetMapping("/variants/{variantId}/detail")
    public ApiResponse<Map<String, Object>> variantDetail(@PathVariable Long variantId) {
        return ApiResponse.ok(service.variantDrawer(variantId));
    }

    // ------------------------------------------------------------------
    // 变体与版本
    // ------------------------------------------------------------------

    /** 变体详情（active 全文 + 版本清单） */
    @GetMapping("/variants/{variantId}")
    public ApiResponse<Map<String, Object>> variant(@PathVariable Long variantId) {
        return ApiResponse.ok(service.variantDetail(variantId));
    }

    /** 版本历史（含 change_log / cascade_type / published_at/by / isCurrent） */
    @GetMapping("/variants/{variantId}/versions")
    public ApiResponse<Map<String, Object>> versionHistory(@PathVariable Long variantId) {
        return ApiResponse.ok(service.versionHistory(variantId));
    }

    /** 版本差异：字段级，仅快照固化字段 */
    @GetMapping("/versions/{vid}/diff")
    public ApiResponse<List<Map<String, Object>>> diff(
            @PathVariable Long vid,
            @RequestParam("to") Long toId) {
        return ApiResponse.ok(service.diff(vid, toId));
    }

    /** 编辑草稿（仅 draft 且无进行中审核；published 409；审核中 40911） */
    @PutMapping("/versions/{vid}")
    public ApiResponse<Map<String, Object>> updateDraft(@PathVariable Long vid,
                                                        @RequestBody MetricVersionUpdateRequest req) {
        return ApiResponse.ok(service.updateDraft(me(), vid, req));
    }

    /** 复制 active 为新草稿（幂等：已有草稿直接返回该草稿 id） */
    @PostMapping("/versions/{vid}/edit")
    public ApiResponse<Map<String, Object>> editAsNewDraft(@PathVariable Long vid) {
        return ApiResponse.ok(service.editAsNewDraft(me(), vid));
    }

    // ------------------------------------------------------------------
    // 审核（单人：发布 / 回滚）
    // ------------------------------------------------------------------

    /** 提交发布审核（发布必填校验一次报全 → 建 METRIC 工单） */
    @PostMapping("/versions/{vid}/publish/apply")
    public ApiResponse<TicketView> publishApply(@PathVariable Long vid, @RequestBody PublishApplyRequest req) {
        return ApiResponse.ok(service.publishApply(me(), vid, req));
    }

    /** 提交回滚审核（第 1 期仅本变体指针回拨） */
    @PostMapping("/variants/{variantId}/rollback/apply")
    public ApiResponse<TicketView> rollbackApply(@PathVariable Long variantId,
                                                 @RequestBody RollbackApplyRequest req) {
        return ApiResponse.ok(service.rollbackApply(me(), variantId, req));
    }

    /** 口径审核池候选（ds_id=0, kind=CALIBER；同构 GovMetricController.auditors） */
    @GetMapping("/auditors")
    public ApiResponse<List<Map<String, Object>>> auditors() {
        return ApiResponse.ok(service.auditors());
    }

    // ------------------------------------------------------------------
    // 废弃 / 删除（多人会签 §4.3：会签人 = 血缘快照全部下游 owner，系统生成）
    // ------------------------------------------------------------------

    /**
     * 提交废弃审核（变体级多人会签）。body 可空（首次发起）或带 {@code retryFromTicketId}
     * （方案 A 驳回重发：继承上一单已通过名单，仅驳回者重新投票）。
     */
    @PostMapping("/variants/{variantId}/deprecate/apply")
    public ApiResponse<TicketView> deprecateApply(@PathVariable Long variantId,
                                                  @RequestBody(required = false) MetricDtos.DeprecateApplyRequest req) {
        return ApiResponse.ok(service.deprecateApply(me(), variantId, req));
    }

    /** 提交删除审核（多人会签，通过后软删 master + 级联废弃 + OM 硬删占位） */
    @DeleteMapping("/metrics/{id}/apply")
    public ApiResponse<TicketView> deleteApply(@PathVariable Long id,
                                               @RequestBody(required = false) MetricDtos.DeleteApplyRequest req) {
        return ApiResponse.ok(service.deleteApply(me(), id, req));
    }

    // ------------------------------------------------------------------
    // OM 同步（第 4 期 §6：运维接口 + 服务端内部约定）
    // ------------------------------------------------------------------

    /** 手动重推单个变体（对账兜底，同步执行，结果即时返回） */
    @PostMapping("/variants/{variantId}/om-resync")
    public ApiResponse<Map<String, Object>> omResync(@PathVariable Long variantId) {
        return ApiResponse.ok(service.omResync(variantId));
    }

    /** OM 同步留痕（metric_om_sync_log 倒序，分页） */
    @GetMapping("/variants/{variantId}/om-logs")
    public ApiResponse<cn.infocenter.common.api.PageResult<Map<String, Object>>> omLogs(
            @PathVariable Long variantId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.omLogs(variantId, page, size));
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private static LoginUser me() {
        return CurrentUserHolder.get();
    }
}
