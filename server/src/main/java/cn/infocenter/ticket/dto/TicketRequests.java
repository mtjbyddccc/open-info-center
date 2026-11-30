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
     *
     * <p><b>多语句（V1.4）</b>：{@code multiStatement=false}（默认）时整段按单条语句判定，
     * 文本中的分号不作为分隔符；true 时按 {@code delimiter} 切分逐条判定，此时 delimiter 必填。
     */
    public record AssessRequest(
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "SQL 不能为空") String sql,
            Boolean multiStatement,
            String delimiter) {

        /** 多语句开关（缺省 false） */
        public boolean multi() {
            return Boolean.TRUE.equals(multiStatement);
        }
    }

    /** 分隔符校验：multiStatement=true 时必填、1~8 可见字符、不得含引号/反斜杠/注释符 */
    public static String normalizeDelimiter(boolean multi, String delimiter) {
        if (!multi) {
            return null;
        }
        if (delimiter == null || delimiter.isBlank()) {
            throw new IllegalArgumentException("多语句模式下分隔符必填");
        }
        String d = delimiter.trim();
        if (d.length() > 8 || d.chars().anyMatch(c -> c <= 0x20 || c > 0x7E)) {
            throw new IllegalArgumentException("分隔符须为 1~8 个可见 ASCII 字符");
        }
        if (d.contains("'") || d.contains("\"") || d.contains("\\") || d.contains("--") || d.contains("/*")) {
            throw new IllegalArgumentException("分隔符不能包含引号、反斜杠或注释符");
        }
        return d;
    }

    /**
     * 提交工单请求（§3）。
     *
     * @param auditorUserIds 勾选的审核人；须 ≥ 服务端算出的 minApprovers，且不得含提交人本人
     * @param multiStatement 多语句开关（V1.4，与 AssessRequest 同口径；预检与提交必须传同一值）
     * @param delimiter      多语句分隔符（multiStatement=true 时必填，与预检一致）
     */
    public record SubmitRequest(
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "标题不能为空") @Size(max = 255, message = "标题不能超过 255 字") String title,
            @NotBlank(message = "变更原因不能为空") @Size(max = 1024, message = "变更原因不能超过 1024 字") String reason,
            @NotBlank(message = "SQL 不能为空") String sql,
            Boolean multiStatement,
            String delimiter,
            List<Long> auditorUserIds,
            String expectExecAt) {

        /** 多语句开关（缺省 false） */
        public boolean multi() {
            return Boolean.TRUE.equals(multiStatement);
        }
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

    /**
     * 重新提审请求（§8.2，V1.4 起支持携带修正后的语句）。
     *
     * <p><b>全部字段可选</b>：空请求体 = 与旧行为一致（只重置会签，语句不变）；
     * 带 {@code sql} = 整单重跑判定链路并替换语句快照（SQL 写错导致执行失败时修正后重新送审）。
     * 此时 {@code auditorUserIds} 也须重新勾选（旧勾选可能不满足新 SQL 的审批要求）。
     */
    public record ResubmitRequest(
            String sql,
            Boolean multiStatement,
            String delimiter,
            String title,
            String reason,
            List<Long> auditorUserIds) {

        /** 是否携带修正后的语句 */
        public boolean hasNewSql() {
            return sql != null && !sql.isBlank();
        }

        /** 多语句开关（缺省 false） */
        public boolean multi() {
            return Boolean.TRUE.equals(multiStatement);
        }
    }

    /**
     * 运维操作报备请求（V14，biz_type='OPS'）。
     *
     * <p>内容主体是自然语言描述（很多操作没有 SQL、定位不到具体库），
     * {@code dsId} 可空；审核人从全平台持 {@code opsaudit} 权限者中勾选 ≥1 人。
     */
    public record OpsApplyRequest(
            @NotBlank(message = "操作标题不能为空") @Size(max = 255, message = "操作标题不能超过 255 字") String opTitle,
            @NotBlank(message = "操作描述不能为空") @Size(max = 5000, message = "操作描述不能超过 5000 字") String opDesc,
            String opSql,
            Long dsId,
            String opTime,
            @Size(max = 255, message = "关联工单号不能超过 255 字") String relatedTickets,
            @NotNull(message = "请勾选审核人") List<Long> auditorUserIds) {
    }
}
