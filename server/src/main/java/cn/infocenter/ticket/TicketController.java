package cn.infocenter.ticket;

import cn.infocenter.auth.AuthService;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.web.ClientIp;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.ticket.dto.TicketDtos.*;
import cn.infocenter.ticket.dto.TicketRequests.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 工单域接口（11 个，契约见 `server/api/02-tickets.md`）。
 *
 * <p>分层约定：本类只做参数绑定、权限点声明与当前用户提取；
 * 所有业务语义（判定、会签、状态机）全部在 {@link TicketService}，
 * 避免「Controller 里藏判定」这种最难审计的写法。
 *
 * <p>权限点说明：
 * <ul>
 *   <li>{@code submit} —— 预检、提交、执行、重提、取消；</li>
 *   <li>{@code approve} —— 审批；列表 {@code scope=all} 也要求它；</li>
 *   <li>{@code cfg} —— 撤销语句放行（管理员专属止损阀）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    // ------------------------------------------------------------------
    // §2 判定预检
    // ------------------------------------------------------------------

    /**
     * 判定预检：返回等级 / 危险项 / 审批人数建议，<b>不落库</b>。
     *
     * <p>这是「服务端重做解析」红线的验证点 —— 请求体只有 {@code dsId} 与 {@code sql}，
     * 不含任何等级字段。
     */
    @PostMapping("/tickets/assess")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<Assessment> assess(@Valid @RequestBody AssessRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.assess(me, req.dsId(), req.sql(), req.multi(), req.delimiter()));
    }

    // ------------------------------------------------------------------
    // §3 提交工单
    // ------------------------------------------------------------------

    @PostMapping("/tickets")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> submit(@Valid @RequestBody SubmitRequest req,
                                          HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.submit(me, req,
                ClientIp.of(request), me.clientVersion()));
    }

    // ------------------------------------------------------------------
    // §3.3 草稿（V21，仅变更工单）
    // ------------------------------------------------------------------

    /**
     * 保存草稿（新建或覆盖编辑）。
     *
     * <p>请求体不带 {@code ticketNo}（路径参数 {@code ticketNo} 为空）= 新建；
     * 带工单号 = 编辑已有草稿（仅本人 + DRAFT 守卫）。
     * 草稿只存原始内容，不跑判定、不校验审核人 —— SQL 写一半也能保存。
     */
    @PostMapping("/tickets/drafts")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> saveDraft(@RequestBody DraftSaveRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.saveDraft(me, null, req));
    }

    @PutMapping("/tickets/{ticketNo}/draft")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> updateDraft(@PathVariable String ticketNo,
                                               @RequestBody DraftSaveRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.saveDraft(me, ticketNo, req));
    }

    /**
     * 提交草稿：请求体与 {@code POST /tickets}（§3）同构且全部字段可选 ——
     * 传了以提交体为准，未传回退草稿原文（支持直接在列表上点提交）。
     * 审核人在此处必传（除非免审批）。
     */
    @PostMapping("/tickets/{ticketNo}/submit-draft")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> submitDraft(@PathVariable String ticketNo,
                                               @RequestBody(required = false) SubmitRequest req,
                                               HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.submitDraft(me, ticketNo, req,
                ClientIp.of(request), me.clientVersion()));
    }

    /** 删除草稿（仅本人 + DRAFT）。返回 data 为 null。 */
    @DeleteMapping("/tickets/{ticketNo}/draft")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> deleteDraft(@PathVariable String ticketNo) {
        LoginUser me = CurrentUserHolder.require();
        ticketService.deleteDraft(me, ticketNo);
        return ApiResponse.ok(null);
    }

    /**
     * 提单前候选审核人池。
     *
     * <p>注意与 {@code GET /admin/datasources/{dsId}/auditors} 的区别：
     * 那个是管理员的配置视图（含已停用行、不排除自己），这个是提单人的选择视图（只含活跃、排除自己）。
     */
    @GetMapping("/datasources/{dsId}/auditors")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<AuditorPool> auditors(@PathVariable Long dsId) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.auditors(me, dsId));
    }

    // ------------------------------------------------------------------
    // §4 工单列表
    // ------------------------------------------------------------------

    @GetMapping("/tickets")
    public ApiResponse<PageResult<TicketListItem>> list(
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long dsId,
            @RequestParam(required = false) String bizType,
            @RequestParam(required = false, defaultValue = "1") int page,
            @RequestParam(required = false, defaultValue = "20") int size) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.list(me, scope, status, dsId, bizType, page, size));
    }

    // ------------------------------------------------------------------
    // §5 详情
    // ------------------------------------------------------------------

    @GetMapping("/tickets/{ticketNo}")
    public ApiResponse<TicketView> detail(@PathVariable String ticketNo) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.detail(me, ticketNo));
    }

    // ------------------------------------------------------------------
    // §6 审批
    // ------------------------------------------------------------------

    @PostMapping("/tickets/{ticketNo}/approve")
    // 不在这里挂 @RequiresPerm(approve)：OPS / CALIBER 工单的审核资格是平台级审核池成员
    // （提单时已逐个校验并写入 ticket_approver），服务端 hasPerm 判断在 TicketService.approve 内分类型执行
    public ApiResponse<TicketView> approve(@PathVariable String ticketNo,
                                           @Valid @RequestBody ApproveRequest req,
                                           HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.approve(me, ticketNo, req,
                ClientIp.of(request), me.clientVersion()));
    }

    // ------------------------------------------------------------------
    // §7 取消
    // ------------------------------------------------------------------

    @PostMapping("/tickets/{ticketNo}/cancel")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> cancel(@PathVariable String ticketNo,
                                          HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.cancel(me, ticketNo,
                ClientIp.of(request), me.clientVersion()));
    }

    // ------------------------------------------------------------------
    // §8.1 执行
    // ------------------------------------------------------------------

    @PostMapping("/tickets/{ticketNo}/execute")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> execute(@PathVariable String ticketNo,
                                           HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.execute(me, ticketNo,
                ClientIp.of(request), me.clientVersion()));
    }

    // ------------------------------------------------------------------
    // §8.2 重新提审
    // ------------------------------------------------------------------

    @PostMapping("/tickets/{ticketNo}/resubmit")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> resubmit(@PathVariable String ticketNo,
                                            @RequestBody(required = false) ResubmitRequest req,
                                            HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.resubmit(me, ticketNo, req,
                ClientIp.of(request), me.clientVersion()));
    }

    // ------------------------------------------------------------------
    // §8.3 撤销语句放行
    // ------------------------------------------------------------------

    @PostMapping("/tickets/{ticketNo}/revoke-whitelist")
    @RequiresPerm(ClientPerms.CFG)
    public ApiResponse<TicketView> revokeWhitelist(@PathVariable String ticketNo,
                                                   @RequestBody(required = false) RevokeWhitelistRequest req,
                                                   HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.revokeWhitelist(me, ticketNo,
                req == null ? null : req.reason(),
                ClientIp.of(request), me.clientVersion()));
    }

    // ------------------------------------------------------------------
    // §9 流转时间线
    // ------------------------------------------------------------------

    @GetMapping("/tickets/{ticketNo}/flow")
    public ApiResponse<List<FlowItem>> flow(@PathVariable String ticketNo) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.flow(me, ticketNo));
    }
}
