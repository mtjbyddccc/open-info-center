package cn.infocenter.gov;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.domain.entity.GovCalcParam;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 计算参数台账（V22 · 口径台账模块之二）。
 *
 * <p>与指标口径台账（{@code /gov/metrics}）<b>相互独立</b>：平级接口、各自维护，
 * 不做 metric_id 从属、不级联、不推 OM。权限点 {@code governance} 控制模块可见与
 * **提交资格**——写操作一律交叉审核（复用平台级口径审核池），无人可免审：
 * 新增 / 修改 / 删除都建 {@code biz_type='CALC_PARAM'} 工单，会签全通过后由
 * {@link GovCalcParamService#applyApprovedTicket} 自动落库 + 留审计。
 *
 * <p>契约见 {@code server/api/06-ops-gov.md} §3。
 */
@RestController
@RequestMapping("/api/v1/gov/calc-params")
@RequiresPerm(ClientPerms.GOVERNANCE)
public class GovCalcParamController {

    private final GovCalcParamService service;

    public GovCalcParamController(GovCalcParamService service) {
        this.service = service;
    }

    /** 分页检索（owner/executor/keyword 过滤） */
    @GetMapping
    public ApiResponse<PageResult<GovCalcParam>> list(
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String executor,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.list(owner, executor, keyword, page, size));
    }

    /** 详情 */
    @GetMapping("/{id}")
    public ApiResponse<GovCalcParam> detail(@PathVariable Long id) {
        return ApiResponse.ok(service.detail(id));
    }

    /**
     * 审核人候选（复用平台级口径审核池，ds_id=0, kind=CALIBER）。
     * 返回结构与 {@code GET /gov/metrics/auditors} 一致。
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
     * 提交「新增计算参数」审核工单。**不直接落库**——工单通过后自动落库（不推 OM）。
     *
     * <p>请求体：`{ "param": {...}, "auditorUserIds": [] }`。
     */
    @PostMapping("/apply")
    public ApiResponse<TicketView> applyCreate(@RequestBody CalcParamApplyRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.applyCreate(me, req.param(), req.auditorUserIds()));
    }

    /**
     * 提交「修改计算参数」审核工单。**不直接更新**——工单通过后自动全字段更新。
     */
    @PutMapping("/{id}/apply")
    public ApiResponse<TicketView> applyUpdate(@PathVariable Long id,
                                               @RequestBody CalcParamApplyRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.applyUpdate(me, id, req.param(), req.auditorUserIds()));
    }

    /**
     * 提交「删除计算参数」审核工单。**不直接删除**——工单通过后自动删除。
     */
    @DeleteMapping("/{id}/apply")
    public ApiResponse<TicketView> applyDelete(@PathVariable Long id,
                                               @RequestBody(required = false) CalcParamDeleteRequest req) {
        LoginUser me = CurrentUserHolder.require();
        List<Long> auditors = req == null ? null : req.auditorUserIds();
        return ApiResponse.ok(service.applyDelete(me, id, auditors));
    }

    // ------------------------------------------------------------------
    // 请求体
    // ------------------------------------------------------------------

    /** 写操作审核申请：计算参数字段 + 审核人（须在平台级口径审核池） */
    public record CalcParamApplyRequest(
            GovCalcParam param,
            List<Long> auditorUserIds) {
    }

    /** 删除审核申请：审核人（也兼容空 body → 42201 提示勾人） */
    public record CalcParamDeleteRequest(
            List<Long> auditorUserIds) {
    }
}
