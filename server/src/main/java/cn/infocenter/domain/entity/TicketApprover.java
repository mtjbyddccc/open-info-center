package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.ApproverStatus;
import cn.infocenter.domain.enums.AuditorKind;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 审批人（{@code ticket_approver}）—— 单人审批与多人会签<b>共用同一张表</b>。
 *
 * <p><b>用途</b>：记录工单勾选的每一个审批人及其审批结果，是「待我审核」入口与审批留痕的统一来源。
 * 即使只勾 1 个人（单人审批）也要写一行 {@code status='PENDING'}，不为单人模式另开代码路径。
 *
 * <p><b>关键约束</b>：
 * <ul>
 *   <li><b>自审禁止</b>：{@code userId} 不得等于工单的 {@code createdBy}，提单时剔除。</li>
 *   <li><b>任一驳回即终态</b>：有人置 {@code REJECTED} 后，工单转 {@code REJECTED}，
 *       其余 {@code PENDING} 的审批人统一置 {@code SKIPPED}，不可再操作。</li>
 *   <li><b>放行条件统一</b>：{@code approved_count == approver_count} 才放行，单人审批是 {@code 1 == 1} 的特例。</li>
 *   <li><b>快照字段</b>：{@code userNameSnapshot} / {@code deptNameSnapshot} 是提单时的快照，
 *       人员改名不影响历史工单展示。</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketApprover {

    /** 主键 */
    private Long id;

    /** → ticket.id */
    private Long ticketId;

    /** → sys_user.id */
    private Long userId;

    /** 姓名快照 */
    private String userNameSnapshot;

    /** 部门快照 */
    private String deptNameSnapshot;

    /** AUDITOR/OWNER（提单时带出） */
    private AuditorKind auditorKind;

    /** 勾选顺序 */
    private Integer seqNo;

    /** PENDING/APPROVED/REJECTED/SKIPPED */
    private ApproverStatus status;

    /** 审批意见（驳回必填） */
    private String opinion;

    /** SCOPE_TOO_LARGE/REASON_INSUFFICIENT/TIMING_UNSUITABLE/USE_SCRIPT/OTHER */
    private String rejectReasonCode;

    /** 审批时间 */
    private LocalDateTime actedAt;

    /** 企微通知时间 */
    private LocalDateTime notifiedAt;

    /** 创建时间 */
    private LocalDateTime createdAt;
}
