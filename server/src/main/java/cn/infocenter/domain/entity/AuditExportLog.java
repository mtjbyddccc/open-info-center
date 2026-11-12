package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.AuditSource;
import cn.infocenter.domain.enums.DbType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 导出日志（{@code audit_export_log}）—— 导出行为留痕，保留 3 年。
 *
 * <p>导出是最大的数据外带通道，因此单独立管。三个容易漏的点：
 * <ol>
 *   <li><b>被拒绝的导出也要写一条</b>（{@code denyReason} 有值、{@code isApproved=false}），
 *       否则「有人试了但没试成」查不到 —— 那恰恰是最该知道的；</li>
 *   <li><b>文件指纹要落</b>（{@code fileSha256}），让「导出的这个文件和当时审计里的是同一个」
 *       可以被证明，也能发现同一份数据被反复导出；</li>
 *   <li>{@code approveTicketNo} 关联导出审批工单号（复用 {@code ticket} 表），两边能对上。</li>
 * </ol>
 *
 * <p>Phase 1 不做会话表，故不存 {@code sessionId}，与 {@code audit_query_log} 保持一致。
 *
 * <p><b>关键约束 —— append-only</b>：本表只允许 INSERT 与 SELECT，
 * 应用层<b>绝不提供 UPDATE / DELETE 方法</b>；过期数据靠归档任务清理（先转存冷存储，再删），
 * 保留删除痕迹。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditExportLog {

    /** 主键 */
    private Long id;

    /** 事件发生时间 */
    private LocalDateTime eventTime;

    /** 导出操作人用户 ID */
    private Long userId;

    /** 操作人姓名快照 */
    private String userName;

    /** 操作人部门名称快照 */
    private String deptName;

    /** 数据源 ID */
    private Long dsId;

    /** 数据源名称快照 */
    private String dsName;

    /** 数据库类型 */
    private DbType dbType;

    /** 导出涉及的表 */
    private String tableName;

    /** 实际导出行数 */
    private Integer rowCount;

    /** 涉及列清单（原始 JSON 文本） */
    private String columnsJson;

    /** 文件指纹 */
    private String fileSha256;

    /** 字节数 */
    private Long fileSize;

    /** 导出通道：CLIENT 客户端下载 / SERVER 服务端生成 */
    private String exportChannel;

    /** 是否经审批放行 */
    private Boolean isApproved;

    /** 对应导出审批工单号 */
    private String approveTicketNo;

    /** 被拒原因 */
    private String denyReason;

    /** 记录来源 */
    private AuditSource source;

    /** 客户端 IP */
    private String ip;

    /** 客户端版本 */
    private String clientVersion;

    /** 入库时间 */
    private LocalDateTime createdAt;
}
