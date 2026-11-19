package cn.infocenter.audit.dto;

import cn.infocenter.query.dto.QueryRequests.AuditQueryLogReport;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 审计上报类请求体（契约见 `server/api/04-audit.md` §4）。
 */
public final class AuditReportRequests {

    private AuditReportRequests() {
    }

    /**
     * 查询日志批量补报（§4）。
     *
     * <p>断网恢复后客户端把本地积压的记录按批推送；单批上限 50 条。
     * {@code clientBatchId} 是幂等键，客户端重试时必须用<b>同一个</b>值，
     * 否则同一批数据会被重复入库、统计翻倍。
     */
    public record BatchQueryLogReport(
            @NotBlank(message = "缺少 clientBatchId")
            @Size(max = 64, message = "clientBatchId 不能超过 64 字符")
            String clientBatchId,

            @NotEmpty(message = "logs 不能为空")
            @Size(max = 50, message = "单批最多 50 条")
            List<@Valid AuditQueryLogReport> logs) {
    }

    /**
     * 批量补报结果。
     *
     * @param accepted   本次真正入库的条数
     * @param duplicated 因幂等而跳过的条数（重发同一批次时等于该批条数）
     */
    public record BatchReportResult(int accepted, int duplicated) {
    }
}
