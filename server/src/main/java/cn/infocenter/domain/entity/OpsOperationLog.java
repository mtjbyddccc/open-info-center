package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 运维操作留痕（{@code ops_operation_log}）—— OPS 工单审批通过后的归档视图。
 *
 * <p><b>来源</b>：运维人员在工作台「运维审计」模块发起
 * {@code biz_type='OPS'} 工单（内容主体是自然语言描述，很多没有 SQL、
 * 定位不到具体库），审批通过后由服务端物化为本表一行（含审批快照）。
 *
 * <p>追溯链：本行 {@code ticket_id / ticket_no} → 工单详情 → 流转时间线（审计）。
 * 保留期暂不限制（追责用）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OpsOperationLog {

    /** 主键 */
    private Long id;

    /** → ticket.id（来源 OPS 工单） */
    private Long ticketId;

    /** 工单号快照 */
    private String ticketNo;

    /** 操作标题（如「刷新销售记录广告费」） */
    private String opTitle;

    /** 操作描述（自然语言主体） */
    private String opDesc;

    /** 实际执行的 SQL（有则附） */
    private String opSql;

    /** 目标库（可空——很多操作定位不到具体库） */
    private Long dsId;

    /** 目标库名快照 */
    private String dsName;

    /** 操作实际发生时间（可补录，缺省 = 提交时间） */
    private LocalDateTime opTime;

    /** 关联工单号（可选，逗号分隔） */
    private String relatedTickets;

    /** 审批快照 JSON：[{userId,userName,kind,opinion,actedAt}] */
    private String approversSnapshot;

    /** 申请人（服务端补全） */
    private Long userId;

    /** 申请人姓名快照 */
    private String userName;

    /** 申请人部门快照 */
    private String deptName;

    /** 申请人 IP */
    private String ip;

    /** 备注 */
    private String remark;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
