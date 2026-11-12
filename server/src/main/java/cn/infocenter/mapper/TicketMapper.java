package cn.infocenter.mapper;

import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.enums.TicketStatus;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code ticket} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/TicketMapper.xml}（显式 SQL，可审计）。
 *
 * <p>状态流转一律走 {@link #updateStatus} 的<b>前置状态守卫</b>，避免并发下的非法流转。
 */
public interface TicketMapper {

    /** 按主键查询 */
    Ticket selectById(@Param("id") Long id);

    /** 按工单号查询（{@code ticket_no} 唯一，提交后回显工单号用） */
    Ticket selectByNo(@Param("ticketNo") String ticketNo);

    /**
     * 新建工单（草稿 / 直接提交由调用方决定）。
     *
     * @return 受影响行数
     */
    int insert(Ticket ticket);

    /**
     * 带前置条件的状态流转（乐观状态机守卫）。
     *
     * <p>只有当前状态等于 {@code fromStatus} 时才会更新，返回 0 表示流转非法或状态已被并发改掉，
     * 调用方应据此拒绝并写审计。
     *
     * @return 受影响行数（0 = 非法流转）
     */
    int updateStatus(@Param("id") Long id,
                     @Param("fromStatus") TicketStatus fromStatus,
                     @Param("toStatus") TicketStatus toStatus);

    /**
     * 更新审批进度计数器（{@code approver_count} / {@code approved_count} / {@code rejected_count}）。
     *
     * <p>冗余在主表上，列表页免联表。
     *
     * @return 受影响行数
     */
    int updateApprovalCounters(@Param("id") Long id,
                                @Param("approverCount") Integer approverCount,
                                @Param("approvedCount") Integer approvedCount,
                                @Param("rejectedCount") Integer rejectedCount);

    /**
     * 撤销该工单带来的「语句放行」（D14）。
     *
     * <p>置 {@code revoked_at = NOW(3)} 与 {@code revoked_by}；已撤销过的工单不会被重复覆盖。
     *
     * @return 受影响行数
     */
    int markRevoked(@Param("id") Long id, @Param("revokedBy") Long revokedBy);

    /**
     * 分页查询某人在某库下提交的工单。
     *
     * @param status 状态过滤，{@code null} 表示不限
     * @return 工单列表
     */
    List<Ticket> selectByDsIdAndCreator(@Param("dsId") Long dsId,
                                         @Param("createdBy") Long createdBy,
                                         @Param("status") TicketStatus status,
                                         @Param("offset") int offset,
                                         @Param("size") int size);

    /**
     * 统计某人在某库下提交的工单数（筛选条件与 {@link #selectByDsIdAndCreator} 一致）。
     *
     * @return 记录数
     */
    long countByDsIdAndCreator(@Param("dsId") Long dsId,
                               @Param("createdBy") Long createdBy,
                               @Param("status") TicketStatus status);

    /**
     * 「待我审核」列表：联查 {@code ticket_approver}，工单处于 {@code PENDING} 且本人在该工单下仍为 {@code PENDING}。
     *
     * @return 待审核工单列表
     */
    List<Ticket> selectPendingForAuditor(@Param("userId") Long userId,
                                         @Param("offset") int offset,
                                         @Param("size") int size);

    /**
     * 「待我审核」数量。
     *
     * @return 待审核工单数
     */
    long countPendingForAuditor(@Param("userId") Long userId);
}
