package cn.infocenter.query;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.web.ClientIp;
import cn.infocenter.query.dto.QueryDtos.*;
import cn.infocenter.query.dto.QueryRequests.*;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 查询与导出管控接口（6 个，契约见 `server/api/03-query-export.md`）。
 *
 * <p>分层约定：本类只做参数绑定、权限点声明与当前用户提取；
 * 判定、执行、审计全部在 {@link QueryExportService}。
 *
 * <p>权限点：
 * <ul>
 *   <li>{@code wb} —— 执行查询 / 查询历史 / 查询上报；</li>
 *   <li>{@code export} —— 导出前检查 / 导出事件上报 / 导出审批工单。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1")
public class QueryController {

    private final QueryExportService service;

    public QueryController(QueryExportService service) {
        this.service = service;
    }

    // ------------------------------------------------------------------
    // §2.1 执行查询
    // ------------------------------------------------------------------

    /**
     * 服务端代执行 SELECT。
     *
     * <p>响应只有数据，无任何连接信息 —— 客户端零直连。
     */
    @PostMapping("/query/run")
    @RequiresPerm(ClientPerms.WB)
    public ApiResponse<QueryResult> run(@Valid @RequestBody RunQueryRequest req,
                                        HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.run(me, req, ClientIp.of(request)));
    }

    // ------------------------------------------------------------------
    // §2.4 查询历史
    // ------------------------------------------------------------------

    @GetMapping("/query/history")
    @RequiresPerm(ClientPerms.WB)
    public ApiResponse<PageResult<QueryHistoryItem>> history(
            @RequestParam(required = false, defaultValue = "1") int page,
            @RequestParam(required = false, defaultValue = "10") int size) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.history(me, page, size));
    }

    // ------------------------------------------------------------------
    // §2.5 查询审计上报
    // ------------------------------------------------------------------

    @PostMapping("/query/audit")
    @RequiresPerm(ClientPerms.WB)
    public ApiResponse<Void> reportQuery(@Valid @RequestBody AuditQueryLogReport req,
                                         HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        service.reportQuery(me, req, ClientIp.of(request));
        return ApiResponse.ok();
    }

    // ------------------------------------------------------------------
    // §3.1 导出前检查
    // ------------------------------------------------------------------

    @PostMapping("/exports/check")
    @RequiresPerm(ClientPerms.EXPORT)
    public ApiResponse<ExportCheckResult> checkExport(@Valid @RequestBody ExportCheckRequest req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.checkExport(me, req));
    }

    // ------------------------------------------------------------------
    // §3.2 记录导出事件
    // ------------------------------------------------------------------

    /**
     * 导出成功与被拒<b>都要调</b> —— 被拒的导出也要留痕。
     */
    @PostMapping("/exports")
    @RequiresPerm(ClientPerms.EXPORT)
    public ApiResponse<Void> reportExport(@Valid @RequestBody AuditExportLogReport req,
                                          HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        service.reportExport(me, req, ClientIp.of(request));
        return ApiResponse.ok();
    }

    // ------------------------------------------------------------------
    // §3.3 提交导出审批工单
    // ------------------------------------------------------------------

    /**
     * 超阈值导出必须走审批。返回的 {@code bizType='EXPORT'}，审批流程与变更工单完全一致。
     *
     * <p>返回类型用 {@code Object} 而非 {@code TicketView}：避免 query 包反向依赖 ticket.dto，
     * 结构本身仍是 {@code TicketView}（字段序列化不受影响）。
     */
    @PostMapping("/exports/tickets")
    @RequiresPerm(value = {ClientPerms.EXPORT, ClientPerms.SUBMIT}, requireAll = true)
    public ApiResponse<Object> submitExportTicket(@Valid @RequestBody ExportTicketRequest req,
                                                  HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.submitExportTicket(me, req, ClientIp.of(request), me.clientVersion()));
    }
}
