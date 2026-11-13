package cn.infocenter.mapper;

import cn.infocenter.domain.entity.AuditExportLog;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code audit_export_log} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/AuditExportLogMapper.xml}（显式 SQL，可审计）。
 *
 * <p><b>append-only</b>：本接口<b>只提供 INSERT 与 SELECT</b>，
 * <b>没有、也不允许有 UPDATE / DELETE 方法</b>。
 */
public interface AuditExportLogMapper {

    /**
     * 写入一条导出日志。
     *
     * <p><b>被拒绝的导出也要写一条</b>（{@code denyReason} 有值、{@code isApproved=false}），
     * 否则「试了但没试成」查不到。{@code id} 由数据库自增生成；
     * {@code createdAt} 取数据库默认值（入库时间）。
     *
     * @return 受影响行数
     */
    int insert(AuditExportLog log);

    /** 审计检索（仅 SELECT，append-only 表不提供 UPDATE / DELETE） */
    java.util.List<AuditExportLog> selectPage(@Param("q") cn.infocenter.audit.dto.AuditQueryParam q);

    /** 与 {@link #selectPage} 同条件的总数 */
    long countPage(@Param("q") cn.infocenter.audit.dto.AuditQueryParam q);

    /**
     * 按条件分页查询导出日志（倒序：最近的在最前）。
     *
     * @param userId    导出操作人用户 ID，可空
     * @param dsId      数据源 ID，可空
     * @param tableName 导出涉及的表，可空
     * @param from      事件发生时间下界（含），可空
     * @param to        事件发生时间上界（含），可空
     * @param offset    偏移量（从 0 开始）
     * @param size      每页条数
     * @return 导出日志列表
     */
    List<AuditExportLog> listByConditions(@Param("userId") Long userId,
                                          @Param("dsId") Long dsId,
                                          @Param("tableName") String tableName,
                                          @Param("from") LocalDateTime from,
                                          @Param("to") LocalDateTime to,
                                          @Param("offset") int offset,
                                          @Param("size") int size);

    /**
     * 按与 {@link #listByConditions} 相同的条件统计条数（用于分页总页数）。
     *
     * @return 符合条件的总条数
     */
    long countByConditions(@Param("userId") Long userId,
                           @Param("dsId") Long dsId,
                           @Param("tableName") String tableName,
                           @Param("from") LocalDateTime from,
                           @Param("to") LocalDateTime to);
}
