package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 查询日志批量补报批次（{@code audit_query_batch}）—— 批量上报的<b>幂等键载体</b>。
 *
 * <p><b>为什么需要独立的批次表</b>：幂等键 {@code (user_id, client_batch_id)} 属于
 * 「一次批量补报」这个对象，而一次补报含<b>多条</b>日志。把这个唯一键加在
 * {@code audit_query_log} 上，同一批的第二行就会撞键（实测确实如此），
 * 整批报 50000。
 *
 * <p>因此：批次表一行 = 一次补报；日志表的 {@code client_batch_id} 只作追溯用，不参与唯一约束。
 *
 * <p><b>并发安全</b>：两个相同的补报同时到达时，靠批次表唯一键让其中一个失败，
 * 且批次插入与日志插入在同一事务里 —— 失败的一方整批回滚，不会出现半批。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditQueryBatch {

    /** 主键 */
    private Long id;

    /** 客户端生成的批次号（UUID，重试必须复用同一个值） */
    private String clientBatchId;

    /** 上报人用户 ID（快照语义，取自登录态） */
    private Long userId;

    /** 上报人姓名快照 */
    private String userName;

    /** 本批日志条数 */
    private Integer logCount;

    /** 记录来源（CLIENT / RECONCILED） */
    private String source;

    /** 客户端 IP（服务端从连接获取） */
    private String ip;

    /** 客户端版本 */
    private String clientVersion;

    /** 入库时间 */
    private LocalDateTime createdAt;
}
