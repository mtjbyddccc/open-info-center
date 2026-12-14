package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Excel 导入临时文件登记（{@code ticket_import_file}，V24）。
 *
 * <p>文件本体在服务器磁盘临时目录（{@code dir/{importId}.xlsx}，importId 为 UUID，
 * 路径永不来自客户端）；本表只登记元数据与生命周期状态。
 *
 * <p><b>状态机</b>：{@code UPLOADED}（已上传未提单）→ {@code BOUND}（已绑定工单）
 * → {@code CONSUMED}（执行成功、文件已删）/ {@code PURGED}（过期已清理）。
 * 上传后放弃（一直 UPLOADED）或工单终态超时的文件由定时清理任务删除。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketImportFile {

    /** 主键 */
    private Long id;

    /** 对外凭据（UUID）；磁盘路径由服务端拼 dir/{import_id}.xlsx */
    private String importId;

    /** 原始文件名（仅展示） */
    private String fileName;

    /** 文件字节数 */
    private Long fileSize;

    /** 选定解析的 sheet 名 */
    private String sheetName;

    /** 数据行数（不含表头） */
    private Long totalRows;

    /** 列元数据快照（JSON 原文：表头 / 推断类型 / nullable） */
    private String columnsMeta;

    /** UPLOADED/BOUND/CONSUMED/PURGED */
    private String status;

    /** → ticket.id（提单后绑定，防一文件多单） */
    private Long ticketId;

    /** 过期清理时间 */
    private LocalDateTime purgedAt;

    /** 上传人 */
    private Long createdBy;

    /** 创建时间 */
    private LocalDateTime createdAt;
}
