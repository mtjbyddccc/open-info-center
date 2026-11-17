package cn.infocenter.ticket.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 工单域入参 DTO（契约见 `server/api/02-tickets.md`）。
 *
 * <p><b>红线</b>：请求体<b>不收</b>任何等级 / 可写集合 / 危险项 / 审批人数结论 ——
 * 这些一律由服务端独立计算。客户端送来的判定结果即使存在也会被忽略。
 */
public final class TicketRequests {

    private TicketRequests() {
    }

    /**
     * 判定预检请求（§2）。
     *
     * <p>纯计算、无副作用、可反复调用。
     */
    public record AssessRequest(
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "SQL 不能为空") String sql) {
    }

    /**
     * 提交工单请求（§3）。
     *
     * @param auditorUserIds 勾选的审核人；须 ≥ 服务端算出的 minApprovers，且不得含提交人本人
     */
    public record SubmitRequest(
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "标题不能为空") @Size(max = 255, message = "标题不能超过 255 字") String title,
            @NotBlank(message = "变更原因不能为空") @Size(max = 1024, message = "变更原因不能超过 1024 字") String reason,
            @NotBlank(message = "SQL 不能为空") String sql,
            List<Long> auditorUserIds,
            String expectExecAt) {
    }

    /**
     * 审批请求（§6）。
     *
     * <p>驳回时 {@code opinion} 与 {@code rejectReasonCode} 均必填 —— 服务端校验，
     * 不能只靠前端禁用按钮。
     */
    public record ApproveRequest(
            @NotBlank(message = "审批结论不能为空") String decision,
            String opinion,
            String rejectReasonCode) {
    }

    /**
     * 撤销放行请求（§8.3）。
     *
     * <p>{@code reason} 可选，写入审计 {@code detail} 便于事后追溯。
     */
    public record RevokeWhitelistRequest(String reason) {
    }
}
