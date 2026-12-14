package cn.infocenter.mapper;

import cn.infocenter.domain.entity.TicketImportProgress;
import org.apache.ibatis.annotations.Param;

/**
 * {@code ticket_import_progress} 数据访问 —— Excel 导入执行进度（一工单一行）。
 *
 * <p>SQL 全部写在 {@code resources/mapper/TicketImportProgressMapper.xml}。
 */
public interface TicketImportProgressMapper {

    /** 初始化进度行（执行器启动时） */
    int insert(TicketImportProgress progress);

    /** 按工单 id 查（前端轮询） */
    TicketImportProgress selectByTicketId(@Param("ticketId") Long ticketId);

    /** 更新阶段与计数（每批 INSERT 后调用；速率每 10 批刷新一次） */
    int updateProgress(@Param("ticketId") Long ticketId,
                       @Param("phase") String phase,
                       @Param("importedRows") Long importedRows,
                       @Param("speedRowsPerSec") Integer speedRowsPerSec,
                       @Param("errorMsg") String errorMsg);

    /** 终态收尾：phase + finished_at + error_msg */
    int markFinished(@Param("ticketId") Long ticketId,
                     @Param("phase") String phase,
                     @Param("errorMsg") String errorMsg);

    /** 重试时重置进度（从建表阶段重新开始） */
    int resetForRetry(@Param("ticketId") Long ticketId,
                      @Param("totalRows") Long totalRows);

    /** 残留 RUNNING（CREATING_TABLE/INSERTING）行的批量置 INTERRUPTED（恢复器用） */
    int markInterrupted(@Param("errorMsg") String errorMsg);
}
