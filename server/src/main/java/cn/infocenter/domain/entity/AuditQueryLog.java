package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.AuditSource;
import cn.infocenter.domain.enums.DbType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 查询日志（{@code audit_query_log}）—— 记录每一次查询行为，保留 6 个月。
 *
 * <p>由客户端异步上报（断网时本地排队，恢复后补报），因此 {@code eventTime} 是
 * <b>查询真正发生的时间</b>（客户端本地时钟），与入库时间 {@code createdAt} 可能相差很远
 * —— 审计要回答「我什么时候查的」，不能用上报时间代替。
 *
 * <p>Phase 1 不做会话表，故不存 {@code sessionId}，一次登录的关联靠
 * {@code userId} + {@code ip} + {@code clientVersion}。
 *
 * <p><b>关键约束 —— append-only</b>：本表只允许 INSERT 与 SELECT，
 * 应用层<b>绝不提供 UPDATE / DELETE 方法</b>；过期数据靠 {@code expireAt} 到期后的
 * 归档任务清理（先转存冷存储，再删），保留删除痕迹。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditQueryLog {

    /** 主键 */
    private Long id;

    /** 查询发生时间（客户端本地时间） */
    private LocalDateTime eventTime;

    /** 查询人用户 ID */
    private Long userId;

    /** 用户姓名快照 */
    private String userName;

    /** 部门名称快照 */
    private String deptName;

    /** 数据源 ID */
    private Long dsId;

    /** 数据源名称快照 */
    private String dsName;

    /** 数据库类型 */
    private DbType dbType;

    /** 涉及的主表 */
    private String tableName;

    /** 查询语句全文 */
    private String sqlText;

    /** 耗时（毫秒） */
    private Integer durationMs;

    /** 返回行数 */
    private Integer rowCount;

    /** 扫描行数 */
    private Long scanRows;

    /** 是否慢查询 */
    private Boolean isSlow;

    /** 是否超时中断 */
    private Boolean isTimeout;

    /** 错误信息 */
    private String errorMsg;

    /** 记录来源 */
    private AuditSource source;

    /** 客户端版本 */
    private String clientVersion;

    /** 客户端 IP */
    private String ip;

    /**
     * 客户端批量补报批次号（幂等键：{@code uk_user_batch = user_id + client_batch_id}）。
     *
     * <p>断网恢复后客户端把本地积压的记录按批上报，重发同一批次不得重复入库。
     * 单条上报（{@code POST /query/audit}）不带批次号，此列为 {@code null}。
     */
    private String clientBatchId;

    /** 归档/清理时间点 */
    private LocalDateTime expireAt;

    /** 入库时间 */
    private LocalDateTime createdAt;
}
