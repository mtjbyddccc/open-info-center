package cn.infocenter.audit;

import java.time.LocalDateTime;

/**
 * 审计保留期常量 —— 三张审计表的归档节奏（对齐 `doc/db_design/05-审计域.md`）。
 *
 * <p><b>为什么要有这个类</b>：{@code audit_query_log.expire_at} 是
 * {@code DATETIME(3) NOT NULL} 且<b>无默认值</b>，写入时漏赋值会直接 SQLIntegrityConstraintViolation。
 * 把保留期集中到这里，避免各处写入点各写一个魔法数字（改策略时漏改一处就出现两套口径）。
 *
 * <p><b>归档而非硬删</b>：到期后先转冷存储再删，保留删除痕迹 ——
 * 审计表的可信度来自「可证明没被改过」，硬删会破坏这个证明。
 *
 * <p>注意：{@code audit_change_log} 与 {@code audit_export_log} 目前<b>没有</b>
 * {@code expire_at} 列（V5 只在 query_log 上建了），因此只有查询日志需要计算保留期。
 */
public final class AuditRetention {

    private AuditRetention() {
    }

    /** 查询日志保留月数（量最大，保留期最短） */
    public static final int QUERY_RETENTION_MONTHS = 6;
    /** 变更日志保留年数（工单/权限变更，需长期可追溯） */
    public static final int CHANGE_RETENTION_YEARS = 3;
    /** 导出日志保留年数（数据外流凭据） */
    public static final int EXPORT_RETENTION_YEARS = 3;

    /**
     * 按事件发生时间推算归档时间点。
     *
     * <p>用 {@code eventTime} 而不是 {@code now()}：断网补报的记录可能滞后数小时甚至数天，
     * 按入库时间算会让「补报的旧记录」比「实时记录」多活一段时间，破坏统一保留期。
     */
    public static LocalDateTime queryLogExpireAt(LocalDateTime eventTime) {
        LocalDateTime base = eventTime == null ? LocalDateTime.now() : eventTime;
        return base.plusMonths(QUERY_RETENTION_MONTHS);
    }
}
