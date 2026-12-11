package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Excel 导入执行进度（{@code ticket_import_progress}，V24）—— 一工单一行。
 *
 * <p>执行器每写入一批（默认 500 行）UPDATE 一次 {@code imported_rows}；
 * 前端轮询本表渲染 Navicat 式进度条。存 DB 而不是内存 Map：
 * 进程重启后进度仍可查（残留 RUNNING 行由 {@code TicketRecoveryRunner} 置 INTERRUPTED）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketImportProgress {

    /** 主键 */
    private Long id;

    /** → ticket.id（唯一） */
    private Long ticketId;

    /** PENDING/CREATING_TABLE/INSERTING/SUCCESS/FAILED/INTERRUPTED */
    private String phase;

    /** 总数据行数 */
    private Long totalRows;

    /** 已写入行数 */
    private Long importedRows;

    /** 失败行数（V1 恒 0：单批失败整单失败） */
    private Long failedRows;

    /** 批大小 */
    private Integer batchSize;

    /** 近段写入速率（行/秒，每 10 批刷新） */
    private Integer speedRowsPerSec;

    /** 失败原因 */
    private String errorMsg;

    /** 开始时间 */
    private LocalDateTime startedAt;

    /** 完成时间 */
    private LocalDateTime finishedAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}
