package cn.infocenter.query.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 查询与导出域的<b>入参</b>（契约见 `server/api/03-query-export.md`）。
 *
 * <p><b>红线</b>：请求体<b>不收</b>「语句类型」「是否只读」「行数上限结论」等字段 ——
 * 全部由服务端解析判定，不信任客户端结论。
 */
public final class QueryRequests {

    private QueryRequests() {
    }

    /**
     * 执行查询（§2.1）。
     *
     * <p>{@code timeoutSec} / {@code maxRows} 服务端会再夹一次上下限，
     * 客户端传再大也不会放大资源上限。
     */
    public record RunQueryRequest(
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "SQL 不能为空") String sql,
            Integer timeoutSec,
            Integer maxRows,
            /** 成本熔断的二次确认 token（首次请求不带，被拦后带上来重发） */
            String confirmToken) {
    }

    /**
     * 查询审计上报（§2.5）。
     *
     * <p>用于「客户端本地缓存的查询体验记录」补登。
     * {@code userName / deptName / dsName / ip} <b>不在此处</b>：由服务端按登录态补全，
     * 防止客户端伪造审计记录。
     */
    public record AuditQueryLogReport(
            @NotBlank(message = "查询发生时间不能为空") String eventTime,
            @NotNull(message = "数据源不能为空") Long dsId,
            String tableName,
            @NotBlank(message = "SQL 不能为空") String sqlText,
            Integer durationMs,
            Integer rowCount,
            Long scanRows,
            Boolean isSlow,
            Boolean isTimeout,
            String errorMsg,
            String clientVersion) {
    }

    /**
     * 导出前检查（§3.1）。
     */
    public record ExportCheckRequest(
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "表名不能为空") @Size(max = 128, message = "表名不能超过 128 字符") String tableName,
            @NotNull(message = "行数不能为空") Integer rowCount,
            List<String> columns) {
    }

    /**
     * 记录导出事件（§3.2）。
     *
     * <p>导出成功与被拒<b>都要调</b>：被拒的导出同样要留痕（{@code denyReason} 有值）。
     */
    public record AuditExportLogReport(
            @NotBlank(message = "导出发生时间不能为空") String eventTime,
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "表名不能为空") @Size(max = 128, message = "表名不能超过 128 字符") String tableName,
            @NotNull(message = "行数不能为空") Integer rowCount,
            List<String> columns,
            /** 导出文件指纹；被拒导出也要有（证明「有个文件被生成了但未放行」） */
            @NotBlank(message = "文件指纹不能为空") @Size(min = 64, max = 64, message = "fileSha256 必须是 64 位 hex")
            String fileSha256,
            Long fileSize,
            Boolean isApproved,
            String approveTicketNo,
            String denyReason) {
    }

    /**
     * 提交导出审批工单（§3.3）。
     *
     * <p>等价于变更工单的语法糖：服务端代构造 {@code ticket(bizType=EXPORT, exportPayload={...})}。
     */
    public record ExportTicketRequest(
            @NotNull(message = "数据源不能为空") Long dsId,
            @NotBlank(message = "表名不能为空") @Size(max = 128, message = "表名不能超过 128 字符") String tableName,
            @NotNull(message = "行数不能为空") Integer rowCount,
            List<String> columns,
            String filter,
            @NotBlank(message = "导出用途不能为空") @Size(max = 1024, message = "导出用途不能超过 1024 字") String reason,
            List<Long> auditorUserIds) {
    }
}
