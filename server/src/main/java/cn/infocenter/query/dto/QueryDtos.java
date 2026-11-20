package cn.infocenter.query.dto;

import java.util.List;

/**
 * 查询与导出域的<b>出参</b>（契约见 `server/api/03-query-export.md`）。
 *
 * <p>请求体见 {@link QueryRequests}。
 *
 * <p><b>红线</b>：`QueryResult` 只返回数据本身，<b>不含任何连接信息</b>
 * （host / port / 账号 / 凭证一律不出服务端）—— 客户端零直连的落地约束。
 */
public final class QueryDtos {

    private QueryDtos() {
    }

    // ==================================================================
    // §2.1 执行查询
    // ==================================================================

    /**
     * 查询结果。
     *
     * @param cols       列名（按 SELECT 顺序）
     * @param rows       行数据；每个元素是列值数组，值可为 String / Number / null
     * @param rowCount   实际返回行数
     * @param durationMs 服务端到目标库的往返耗时
     * @param truncated  是否因 {@code maxRows} 被截断（true = 还有更多行没返回）
     * @param isSlow     是否慢查询（>5s，落审计时标记）
     * @param logId      本条 {@code audit_query_log.id}，客户端对账用
     */
    public record QueryResult(
            List<String> cols,
            List<List<Object>> rows,
            int rowCount,
            int durationMs,
            boolean truncated,
            boolean isSlow,
            Long logId) {
    }

    // ==================================================================
    // §2.4 查询历史
    // ==================================================================

    /**
     * 查询历史条目（来自 {@code audit_query_log}，按 {@code event_time} 倒序）。
     *
     * @param eventTime 查询发生时间（不是入库时间 —— 断网补报时两者可差数小时）
     * @param sqlText   SQL 文本，截断至 200 字符
     */
    public record QueryHistoryItem(
            String eventTime,
            String dsName,
            /** 数据源分级 L1/L2/L3（按 ds_id 实时关联，非事件时快照） */
            String dsTier,
            String sqlText,
            Integer durationMs,
            Integer rowCount,
            boolean isSlow,
            boolean isTimeout) {
    }

    // ==================================================================
    // §3.1 导出前检查
    // ==================================================================

    /**
     * 导出前检查结论（三态）。
     *
     * @param decision   {@code ALLOW} / {@code NEED_APPROVAL} / {@code DENY}
     * @param threshold  该库的 {@code export_row_threshold}
     * @param denyReason {@code DENY} 时的原因；其余情况为 null
     */
    public record ExportCheckResult(
            String decision,
            Integer threshold,
            String denyReason) {
    }
}
