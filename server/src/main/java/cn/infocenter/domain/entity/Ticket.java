package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.DbType;
import cn.infocenter.domain.enums.StmtClass;
import cn.infocenter.domain.enums.TicketBizType;
import cn.infocenter.domain.enums.TicketStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 工单（{@code ticket}）—— 变更工单与导出审批<b>共用同一张表</b>，靠 {@code bizType} 区分。
 *
 * <p><b>用途</b>：承载一次「要改库 / 要导出」的申请，串起判定快照 → 审批 → 执行 → 放行全链路。
 *
 * <p><b>关键约束</b>：
 * <ul>
 *   <li><b>判定快照不可重算</b>：{@code stmtClass} / {@code minApprovers} / {@code requireOwner} /
 *       {@code dangerSnapshot} 在提交时写入，之后规则改了也不影响已提工单。</li>
 *   <li><b>审批人数校验</b>：提交时要求 {@code approverCount >= minApprovers}；
 *       {@code requireOwner=true} 时勾选人中至少含 1 名数据 Owner。</li>
 *   <li><b>放行撤销</b>：{@code revokedAt} 非空表示该工单带来的「语句放行」（D14）已失效，
 *       {@code revokedBy} 记录撤销人。</li>
 *   <li><b>状态机</b>：仅允许 DRAFT→PENDING→APPROVED→EXECUTING→SUCCESS/FAILED 等既定流转，
 *       非法流转由服务端拒绝并写审计。</li>
 * </ul>
 *
 * <p>「审批通过」与「执行」是两步：审批只到 {@code APPROVED}，由提交人点「立即执行」才落库。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Ticket {

    /** 主键 */
    private Long id;

    /** T + yyyyMMdd + 6 位序列（唯一） */
    private String ticketNo;

    /** CHANGE 变更 / EXPORT 导出审批 */
    private TicketBizType bizType;

    /** → ds_datasource.id */
    private Long dsId;

    /** 数据源名快照 */
    private String dsNameSnapshot;

    /** 类型快照 */
    private DbType dbTypeSnapshot;

    /** 工单标题 */
    private String title;

    /** 变更原因 / 导出用途 */
    private String reason;

    /** DRAFT/PENDING/APPROVED/EXECUTING/SUCCESS/FAILED/REJECTED/CANCELED */
    private TicketStatus status;

    /** 判定快照 READ_ONLY/NORMAL/HIGH_RISK */
    private StmtClass stmtClass;

    /** 判定时的所需审批人数：0=免审批 1=单人 ≥2=多人会签 */
    private Integer minApprovers;

    /** 是否必须含数据 Owner 审批 */
    private Boolean requireOwner;

    /** 预估影响行数 */
    private Long estAffectedRows;

    /** 预估扫描行数 */
    private Long estScanRows;

    /** 是否全表变更 */
    private Boolean isFullTable;

    /** 判定明细快照：命中规则/危险项/判定依据（JSON 原文） */
    private String dangerSnapshot;

    /** 勾选的审批人数 */
    private Integer approverCount;

    /** 已通过人数 */
    private Integer approvedCount;

    /** 已驳回人数 */
    private Integer rejectedCount;

    /** biz_type=EXPORT 时的申请内容（JSON 原文） */
    private String exportPayload;

    /** biz_type=OPS 时的申请内容（V14，JSON 原文：opTitle/opDesc/opSql/dsId/opTime/relatedTickets） */
    private String opsPayload;

    /** 草稿原始内容（仅 DRAFT 态使用，JSON 原文：sql/multiStatement/delimiter）；提交时才跑判定，提交后保留作溯源 */
    private String draftPayload;

    /** biz_type=IMPORT 时的导入定义（V24，JSON 原文：importId/fileName/sheetName/targetTable/columns/totalRows） */
    private String importPayload;

    /** 期望执行时间 */
    private LocalDateTime expectExecAt;

    /** 提交时间 */
    private LocalDateTime submittedAt;

    /** 全部通过时间 */
    private LocalDateTime approvedAt;

    /** 执行完成时间 */
    private LocalDateTime executedAt;

    /** 执行批次号（重试递增） */
    private Integer execBatchNo;

    /** 撤销时间；非空则该工单的语句放行失效 */
    private LocalDateTime revokedAt;

    /** 撤销人 */
    private Long revokedBy;

    /** 执行失败原因 */
    private String errorMsg;

    /** 提交人 */
    private Long createdBy;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}
