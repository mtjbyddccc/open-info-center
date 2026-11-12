package cn.infocenter.mapper;

import cn.infocenter.domain.entity.TicketApprover;
import cn.infocenter.domain.enums.ApproverStatus;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code ticket_approver} 数据访问 —— 单人审批与多人会签共用一张表。
 *
 * <p>SQL 全部写在 {@code resources/mapper/TicketApproverMapper.xml}（显式 SQL，可审计）。
 */
public interface TicketApproverMapper {

    /**
     * 查询工单的全部审批人，按 {@code seq_no} 升序（= 勾选顺序）。
     *
     * @return 审批人列表
     */
    List<TicketApprover> selectByTicketId(@Param("ticketId") Long ticketId);

    /**
     * 新增一个审批人（提单时写入，{@code status} 默认 {@code PENDING}）。
     *
     * @return 受影响行数
     */
    int insert(TicketApprover approver);

    /**
     * 写入审批意见与审批结果，同时置 {@code acted_at = NOW(3)}。
     *
     * @param status          审批结果；驳回时传 {@code REJECTED}
     * @param opinion         审批意见，驳回必填
     * @param rejectReasonCode 驳回归因，可为 {@code null}
     * @return 受影响行数
     */
    int updateOpinion(@Param("id") Long id,
                      @Param("status") ApproverStatus status,
                      @Param("opinion") String opinion,
                      @Param("rejectReasonCode") String rejectReasonCode);

    /**
     * 统计已通过人数。
     *
     * @return 通过人数
     */
    int countApproved(@Param("ticketId") Long ticketId);

    /**
     * 统计已驳回人数。
     *
     * @return 驳回人数
     */
    int countRejected(@Param("ticketId") Long ticketId);

    /**
     * 统计待审批人数。
     *
     * @return 待审批人数
     */
    int countPending(@Param("ticketId") Long ticketId);

    /**
     * 会签终止（任一驳回）时，把该工单其余 {@code PENDING} 的审批人置 {@code SKIPPED}，
     * 同时置 {@code acted_at = NOW(3)}，使其不可再操作。
     *
     * @return 受影响行数（被跳过的人数）
     */
    int skipRemaining(@Param("ticketId") Long ticketId);
}
