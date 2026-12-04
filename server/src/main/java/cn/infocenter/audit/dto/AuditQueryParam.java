package cn.infocenter.audit.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 审计检索的公共查询条件（三表共用，按需取用）。
 *
 * <p>三张审计表的过滤维度不同，但公共维度一致（`userId` / `dsId` / 时间区间 / 分页）。
 * 用同一个参数对象传入，MyBatis XML 里的 `filter` 片段可以三处复用，
 * 避免三份几乎相同的 WHERE 各自漂移。
 *
 * <p>用 {@code @Data} 而非 record：MyBatis 取值走 getter，参数名绑定更直观。
 */
@Data
public class AuditQueryParam {

    // ---- 公共 ----
    private Long userId;
    private Long dsId;
    /** 闭区间起点（按 event_time） */
    private LocalDateTime from;
    /** 闭区间终点 */
    private LocalDateTime to;
    private int offset;
    private int size;

    // ---- audit_query_log 扩展 ----
    private String tableName;
    /** SQL 关键词（LIKE %kw%） */
    private String sqlKeyword;
    private Boolean isSlow;
    private Boolean isTimeout;
    /** CLIENT / DB / RECONCILED */
    private String source;

    // ---- audit_change_log 扩展 ----
    private String category;
    private String action;
    private String bizType;
    private String bizNo;
    /** 工单业务类型快照（change-logs 专用）：CHANGE/EXPORT/OPS/CALIBER */
    private String ticketBizType;
    private String operatorRole;

    // ---- audit_export_log 扩展 ----
    private Boolean isApproved;
}
