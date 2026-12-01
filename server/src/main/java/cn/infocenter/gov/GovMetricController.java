package cn.infocenter.gov;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.domain.entity.GovMetric;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
 * 指标口径台账（需求 11 · 口径审计，V15/V16）。
 *
 * <p>权限点 {@code governance}（V14 已注册）：控制口径模块可见与**提交资格**——
 * **V16 起写操作一律交叉审核**（平台级口径审核池），无人可免审：
 * 新增 / 修改 / 删除都建 {@code biz_type='CALIBER'} 工单，会签全通过后
 * 由 {@link GovMetricService#applyApprovedTicket} 自动落库 + 触发 OM 推送 + 留审计。
 *
 * <p>契约见 {@code server/api/06-ops-gov.md} §2 与
 * {@code doc/db_design/08-运维审计与口径审计域.md} §2.3a。
 */
@RestController
@RequestMapping("/api/v1/gov/metrics")
@RequiresPerm(ClientPerms.GOVERNANCE)
public class GovMetricController {

    private final GovMetricService service;

    public GovMetricController(GovMetricService service) {
        this.service = service;
    }

    /** 分页检索（domain/owner/status/keyword 过滤，含同步状态列） */
    @GetMapping
    public ApiResponse<PageResult<GovMetric>> list(
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.list(domain, owner, status, keyword, page, size));
    }

    /** 详情 */
    @GetMapping("/{id}")
    public ApiResponse<GovMetric> detail(@PathVariable Long id) {
        return ApiResponse.ok(service.detail(id));
    }

    /**
     * 口径审核人候选（V16）：平台级口径审核池（ds_id=0, kind=CALIBER）的在用成员，
     * 供提交审核工单时勾选。返回结构与 {@code GET /ops-audit/auditors} 一致。
     */
    @GetMapping("/auditors")
    public ApiResponse<List<Map<String, Object>>> auditors() {
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        for (cn.infocenter.domain.entity.SysUser u : service.listCaliberAuditors()) {
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("userId", u.getId());
            item.put("username", u.getUsername());
            item.put("name", u.getName());
            item.put("deptName", u.getDeptName());
            items.add(item);
        }
        return ApiResponse.ok(items);
    }

    /**
     * 提交「新增指标」审核工单。**不直接落库**——工单通过后自动落库 + 推 OM。
     *
     * <p>请求体：指标字段 + `auditorUserIds`（须在平台级口径审核池）。
     */
    @PostMapping("/apply")
    public ApiResponse<TicketView> applyCreate(@RequestBody GovMetricApplyRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.applyCreate(me, req.metric(), req.auditorUserIds()));
    }

    /**
     * 提交「修改指标」审核工单。**不直接更新**——工单通过后自动更新 + 重推 OM。
     */
    @PutMapping("/{id}/apply")
    public ApiResponse<TicketView> applyUpdate(@PathVariable Long id,
                                               @RequestBody GovMetricApplyRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.applyUpdate(me, id, req.metric(), req.auditorUserIds()));
    }

    /**
     * 提交「删除指标」审核工单。**不直接删除**——工单通过后自动删除（含 OM 侧）。
     */
    @DeleteMapping("/{id}/apply")
    public ApiResponse<TicketView> applyDelete(@PathVariable Long id,
                                               @RequestBody(required = false) GovMetricDeleteRequest req) {
        LoginUser me = CurrentUserHolder.require();
        List<Long> auditors = req == null ? null : req.auditorUserIds();
        return ApiResponse.ok(service.applyDelete(me, id, auditors));
    }

    /** 手动重推 OM（synced_to_om=3 失败态时前端「重试」按钮） */
    @PostMapping("/{id}/resync")
    public ApiResponse<Void> resync(@PathVariable Long id) {
        LoginUser me = CurrentUserHolder.require();
        service.resync(me, id);
        return ApiResponse.ok(null);
    }

    // ------------------------------------------------------------------
    // 请求体
    // ------------------------------------------------------------------

    /** 写操作审核申请：指标字段 + 审核人（须在平台级口径审核池） */
    public record GovMetricApplyRequest(
            GovMetric metric,
            List<Long> auditorUserIds) {
    }

    /** 删除审核申请：审核人（也兼容空 body → 42201 提示勾人） */
    public record GovMetricDeleteRequest(
            List<Long> auditorUserIds) {
    }
}
