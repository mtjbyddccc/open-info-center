package cn.infocenter.mapper;

import cn.infocenter.domain.entity.AuditQueryLog;
import cn.infocenter.domain.enums.AuditSource;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code audit_query_log} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/AuditQueryLogMapper.xml}（显式 SQL，可审计）。
 *
 * <p><b>append-only</b>：本接口<b>只提供 INSERT 与 SELECT</b>，
 * <b>没有、也不允许有 UPDATE / DELETE 方法</b>。唯一的 DELETE 是
 * {@link #purgeExpired(LocalDateTime)} —— 它属于归档清理任务，不属于审计表自身的变更。
 */
public interface AuditQueryLogMapper {

    /**
     * 写入一条查询日志。
     *
     * <p>{@code id} 由数据库自增生成；{@code createdAt} 取数据库默认值（入库时间）。
     *
     * @return 受影响行数
     */
    int insert(AuditQueryLog log);

    /** 审计检索（仅 SELECT，append-only 表不提供 UPDATE / DELETE） */
    java.util.List<AuditQueryLog> selectPage(@Param("q") cn.infocenter.audit.dto.AuditQueryParam q);

    /** 与 {@link #selectPage} 同条件的总数 */
    long countPage(@Param("q") cn.infocenter.audit.dto.AuditQueryParam q);

    /**
     * 按条件分页查询查询日志（倒序：最近的在最前）。
     *
     * @param userId    查询人用户 ID，可空
     * @param dsId      数据源 ID，可空
     * @param tableName 涉及的主表，可空
     * @param source    记录来源，可空
     * @param isSlow    是否慢查询，可空（{@code true} 只看慢查询，{@code false} 只看非慢查询）
     * @param from      事件发生时间下界（含），可空
     * @param to        事件发生时间上界（含），可空
     * @param offset    偏移量（从 0 开始）
     * @param size      每页条数
     * @return 查询日志列表
     */
    List<AuditQueryLog> listByConditions(@Param("userId") Long userId,
                                         @Param("dsId") Long dsId,
                                         @Param("tableName") String tableName,
                                         @Param("source") AuditSource source,
                                         @Param("isSlow") Boolean isSlow,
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
                           @Param("source") AuditSource source,
                           @Param("isSlow") Boolean isSlow,
                           @Param("from") LocalDateTime from,
                           @Param("to") LocalDateTime to);

    /**
     * 查询已到期（{@code expire_at} 早于指定时间）的数据，用于归档任务<b>先转存冷存储</b>。
     *
     * @param before 归档时间点
     * @return 待归档的数据列表
     */
    List<AuditQueryLog> listExpired(@Param("before") LocalDateTime before);

    /**
     * 清理已归档的过期数据。
     *
     * <p><b>这是本表唯一允许的 DELETE</b>，属于归档任务而非审计表变更 ——
     * 必须先由 {@link #listExpired(LocalDateTime)} 转存冷存储后再调用，
     * <b>保留删除痕迹</b>，不提供「直接删、没留痕」的路径。
     *
     * @param before 归档时间点
     * @return 受影响行数
     */
    int purgeExpired(@Param("before") LocalDateTime before);
}
