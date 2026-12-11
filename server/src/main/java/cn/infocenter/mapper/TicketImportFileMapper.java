package cn.infocenter.mapper;

import cn.infocenter.domain.entity.TicketImportFile;
import org.apache.ibatis.annotations.Param;

/**
 * {@code ticket_import_file} 数据访问 —— Excel 导入临时文件登记 / 生命周期。
 *
 * <p>SQL 全部写在 {@code resources/mapper/TicketImportFileMapper.xml}（显式 SQL，可审计）。
 */
public interface TicketImportFileMapper {

    /** 新增上传登记行（importId 由服务端生成 UUID） */
    int insert(TicketImportFile file);

    /** 按 importId 查（提单 / 执行时校验） */
    TicketImportFile selectByImportId(@Param("importId") String importId);

    /**
     * 绑定工单：守卫 status='UPLOADED'（防一文件多单的竞态），同时更新列快照与状态。
     *
     * @return 受影响行数（0 = 已被绑定或已清理）
     */
    int bindTicket(@Param("id") Long id,
                   @Param("ticketId") Long ticketId,
                   @Param("sheetName") String sheetName,
                   @Param("totalRows") Long totalRows,
                   @Param("columnsMeta") String columnsMeta);

    /** 执行成功后置 CONSUMED（文件已删，不可再执行） */
    int markConsumed(@Param("id") Long id);

    /** 过期清理：置 PURGED + purged_at（文件本体由清理任务删除） */
    int markPurged(@Param("id") Long id);

    /** 未绑定工单且超时的登记行（清理任务用） */
    java.util.List<TicketImportFile> selectUnboundExpired(@Param("before") java.time.LocalDateTime before);

    /** 已绑定工单且工单已终态、超时的登记行（清理任务用） */
    java.util.List<TicketImportFile> selectBoundExpired(@Param("before") java.time.LocalDateTime before);
}
