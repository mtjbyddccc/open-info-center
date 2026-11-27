package cn.infocenter.mapper;

import cn.infocenter.domain.entity.TicketSql;
import cn.infocenter.domain.enums.ExecStatus;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code ticket_sql} 数据访问 —— 工单语句明细 / 放行模板 / 执行结果同表。
 *
 * <p>SQL 全部写在 {@code resources/mapper/TicketSqlMapper.xml}（显式 SQL，可审计）。
 */
public interface TicketSqlMapper {

    /**
     * 查询工单下的全部语句，按 {@code seq_no} 升序（执行顺序即工单内顺序）。
     *
     * @return 语句列表
     */
    List<TicketSql> selectByTicketId(@Param("ticketId") Long ticketId);

    /**
     * 批量查询多张工单的语句明细（审计页一页多条工单日志时避免 N+1）。
     *
     * <p>返回顺序为 {@code ticket_id, seq_no} 升序，调用方按 {@code ticketId} 分组。
     *
     * @param ticketIds 工单 id 集合，<b>不能为空</b>（空集合会拼出非法 SQL）
     * @return 语句列表
     */
    List<TicketSql> selectByTicketIds(@Param("ticketIds") List<Long> ticketIds);

    /**
     * 新增一条工单语句（判定快照 + 放行模板同时写入）。
     *
     * @return 受影响行数
     */
    int insert(TicketSql sql);

    /**
     * 写回单条语句的执行结果，同时置 {@code executed_at = NOW(3)}。
     *
     * @param affectedRows 实际影响行数，可为 {@code null}
     * @param errorCode    错误码，可为 {@code null}
     * @param errorMsg     错误信息，可为 {@code null}
     * @param durationMs   执行耗时（毫秒），可为 {@code null}
     * @return 受影响行数
     */
    int updateExecResult(@Param("id") Long id,
                         @Param("execStatus") ExecStatus execStatus,
                         @Param("affectedRows") Long affectedRows,
                         @Param("errorCode") String errorCode,
                         @Param("errorMsg") String errorMsg,
                         @Param("durationMs") Integer durationMs);

    /**
     * <b>D14 语句放行名单匹配</b> —— 查「本人 + 该库 + 该表 + 该语句模板哈希」是否已被放行。
     *
     * <p><b>语义</b>：命中返回该条已放行语句（{@link TicketSql}），未命中返回 {@code null}。
     * 命中条件同时满足以下四点：
     * <ol>
     *   <li><b>个人专属</b>：工单提交人 {@code ticket.created_by = userId}；</li>
     *   <li><b>限本库</b>：{@code ticket.ds_id = dsId}；</li>
     *   <li><b>限本表</b>：{@code ticket_sql.target_table = targetTable}；</li>
     *   <li><b>限本模板</b>：{@code ticket_sql.stmt_hash = stmtHash}（SHA-256 of 归一化模板）。</li>
     * </ol>
     * 并且该工单必须<b>已通过</b>（{@code ticket.status IN ('APPROVED','SUCCESS')}）且<b>未被撤销</b>
     * （{@code ticket.revoked_at IS NULL}）。
     *
     * <p>即：<b>只要返回非 null，该语句即可免审直接执行</b>；返回 {@code null} 则必须走审批工单。
     * 走 {@code ticket_sql.idx_lookup (target_table, stmt_hash)} 索引，{@code ref} 命中。
     *
     * @param userId      提交人用户 id（放行名单归属人）
     * @param dsId        数据源 id
     * @param targetTable 语句的目标表（与授权表 {@code table_name} 对齐）
     * @param stmtHash    语句模板哈希 SHA-256(stmt_template)
     * @return 命中的放行语句，未命中返回 {@code null}
     */
    TicketSql selectWhitelistHit(@Param("userId") Long userId,
                                 @Param("dsId") Long dsId,
                                 @Param("targetTable") String targetTable,
                                 @Param("stmtHash") String stmtHash);

    /**
     * 重新提审时清空整单执行结果：exec_status 复位 PENDING、结果列全部清空。
     *
     * @return 受影响行数
     */
    int resetExecResult(@Param("ticketId") Long ticketId);

    /**
     * 重新提审并替换语句：先删光旧语句行，再按新判定重新写。
     *
     * <p>删除而不是「逐条更新」：语句条数可能增减（多条变一条 / 一条变多条），
     * 逐条对位更新会残留旧行或序号错乱，而 {@code seq_no} 就是执行顺序。
     *
     * <p>旧语句留痕：删行前把语句摘要写进审计 {@code detail}（见
     * {@code TicketService.sqlDigestOf}），否则改完语句后旧 SQL 就再也查不到了。
     *
     * @return 被删除的行数
     */
    int deleteByTicketId(@Param("ticketId") Long ticketId);
}
