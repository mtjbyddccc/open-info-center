package cn.infocenter.mapper;

import cn.infocenter.domain.entity.AuditChangeLog;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code audit_change_log} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/AuditChangeLogMapper.xml}（显式 SQL，可审计）。
 *
 * <p>本表<b>仅服务端写入</b>，覆盖工单全生命周期、登录登出、权限变更、数据源与策略变更，
 * 并<b>兼工单流转日志</b>职责。
 *
 * <p><b>append-only</b>：本接口<b>只提供 INSERT 与 SELECT</b>，
 * <b>没有、也不允许有 UPDATE / DELETE 方法</b>。
 */
public interface AuditChangeLogMapper {

    /**
     * 写入一条变更日志。
     *
     * <p>{@code category} 与 {@code action} 必填；{@code id} 由数据库自增生成；
     * {@code createdAt} 取数据库默认值（入库时间）。
     *
     * @return 受影响行数
     */
    int insert(AuditChangeLog log);

    /** 审计检索（仅 SELECT，append-only 表不提供 UPDATE / DELETE） */
    java.util.List<AuditChangeLog> selectPage(@Param("q") cn.infocenter.audit.dto.AuditQueryParam q);

    /** 与 {@link #selectPage} 同条件的总数 */
    long countPage(@Param("q") cn.infocenter.audit.dto.AuditQueryParam q);

    /**
     * 审计检索页「人员」筛选下拉的候选集：三张审计表里出现过的操作人。
     *
     * <p>返回 {@code userId / userName / deptName}，姓名与部门取快照的聚合值。
     * 不查 {@code sys_user}：审计员没有 USERMGR 权限，且只需要「真的产生过审计事件的人」。
     */
    java.util.List<java.util.Map<String, Object>> selectDistinctUsers();

    /**
     * 审计检索页「数据库 → 表」二级联动下拉的候选集。
     *
     * <p>只覆盖 {@code audit_query_log} 与 {@code audit_export_log}（变更日志没有 table_name 维度），
     * 返回 {@code dsId / dsName / tableName}，即「审计里实际出现过的库表」。
     */
    java.util.List<java.util.Map<String, Object>> selectDistinctTables();

    /**
     * 按条件分页查询变更日志（倒序：最近的在最前）。
     *
     * @param category 事件大类，可空
     * @param action   具体动作字面值，可空（如 {@code REVOKE}；取值见 AuditAction 字典）
     * @param bizType  业务对象类型，可空
     * @param bizId    业务主键，可空
     * @param userId   操作人用户 ID，可空
     * @param dsId     数据源 ID，可空
     * @param from     事件发生时间下界（含），可空
     * @param to       事件发生时间上界（含），可空
     * @param offset   偏移量（从 0 开始）
     * @param size     每页条数
     * @return 变更日志列表
     */
    List<AuditChangeLog> listByConditions(@Param("category") AuditCategory category,
                                           @Param("action") String action,
                                           @Param("bizType") AuditBizType bizType,
                                           @Param("bizId") Long bizId,
                                           @Param("userId") Long userId,
                                           @Param("dsId") Long dsId,
                                           @Param("from") LocalDateTime from,
                                           @Param("to") LocalDateTime to,
                                           @Param("offset") int offset,
                                           @Param("size") int size);

    /**
     * 按与 {@link #listByConditions} 相同的条件统计条数（用于分页总页数）。
     *
     * @return 符合条件的总条数
     */
    long countByConditions(@Param("category") AuditCategory category,
                           @Param("action") String action,
                           @Param("bizType") AuditBizType bizType,
                           @Param("bizId") Long bizId,
                           @Param("userId") Long userId,
                           @Param("dsId") Long dsId,
                           @Param("from") LocalDateTime from,
                           @Param("to") LocalDateTime to);

    /**
     * 查询某个业务对象的全部变更记录（工单详情页时间线）。
     *
     * <p>按 {@code seqNo}、{@code eventTime} 升序返回，同一工单内的流水号在写入时递增，
     * 因此顺序即时间线顺序。{@code category='TICKET'} 时本方法即工单流转日志，
     * <b>不用 JOIN {@code ticket_flow} 表</b>（该表已并入本表）。
     *
     * @param bizType 业务对象类型
     * @param bizId   业务主键
     * @return 按流水号升序的变更日志列表
     */
    List<AuditChangeLog> listByBiz(@Param("bizType") AuditBizType bizType,
                                    @Param("bizId") Long bizId);
}
