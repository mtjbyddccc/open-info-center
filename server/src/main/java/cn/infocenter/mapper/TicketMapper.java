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

    /** 按主键批量查询（审计页批量取 OPS/CALIBER 工单的 ops_payload 用，可含不存在 id） */
    List<Ticket> selectByIds(@Param("ids") List<Long> ids);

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

    // ------------------------------------------------------------------
    // 工单域业务补充（TicketService / TicketExecutor 用）
    // ------------------------------------------------------------------

    /** 工单号前缀（T+yyyyMMdd）下的已有工单数 —— 工单号生成计数用 */
    long selectCountByNoPrefix(@Param("prefix") String prefix);

    /**
     * 组合过滤分页（工单列表 scope=mine / all）。
     *
     * @param createdBy 提交人（scope=mine 时必填；all 时传 null）
     * @param statusList 状态过滤（多值，{@code null} 或空表示不限）
     * @param dsId      数据源过滤，可空
     * @param bizType   业务类型过滤，可空
     * @return 工单列表（created_at 倒序）
     */
    List<Ticket> selectPageFiltered(@Param("createdBy") Long createdBy,
                                    @Param("statusList") List<TicketStatus> statusList,
                                    @Param("dsId") Long dsId,
                                    @Param("bizType") String bizType,
                                    @Param("offset") int offset,
                                    @Param("size") int size);

    /** 与 {@link #selectPageFiltered} 同条件的总数 */
    long countPageFiltered(@Param("createdBy") Long createdBy,
                           @Param("statusList") List<TicketStatus> statusList,
                           @Param("dsId") Long dsId,
                           @Param("bizType") String bizType);

    /** 提交流转：守卫 DRAFT → PENDING，同时置 submitted_at（返回 0 = 非法流转） */
    int markSubmitted(@Param("id") Long id);

    /**
     * 指标台账草稿冻结判定：某 biz_type 下引用指定版本的 PENDING 工单（ops_payload 含 versionId）。
     * 契约 07-metric-registry §3.2：审核中草稿冻结（编辑返回 40911），驳回后自动解锁。
     */
    List<Ticket> selectPendingByPayloadVersion(@Param("bizType") String bizType,
                                               @Param("versionId") Long versionId);

    /** 草稿内容写回（标题/原因/草稿原文）：守卫 DRAFT，返回 0 = 状态冲突 */
    int updateDraftContent(@Param("id") Long id,
                           @Param("title") String title,
                           @Param("reason") String reason,
                           @Param("draftPayload") String draftPayload);

    /** 草稿提交时写回判定快照（服务端重跑判定后的结论 + 审批人数 + 期望执行时间）：守卫 DRAFT */
    int updateSubmitContent(@Param("id") Long id,
                            @Param("stmtClass") String stmtClass,
                            @Param("minApprovers") Integer minApprovers,
                            @Param("requireOwner") Boolean requireOwner,
                            @Param("estAffectedRows") Long estAffectedRows,
                            @Param("estScanRows") Long estScanRows,
                            @Param("isFullTable") Boolean isFullTable,
                            @Param("dangerSnapshot") String dangerSnapshot,
                            @Param("approverCount") Integer approverCount,
                            @Param("expectExecAt") String expectExecAt);

    /** 免审/放行直批：守卫 DRAFT → APPROVED，同时置 approved_at 与 submitted_at */
    int markApprovedFromDraft(@Param("id") Long id);

    /** 会签全通过：守卫 PENDING → APPROVED，同时置 approved_at */
    int markApproved(@Param("id") Long id);

    /** 开始执行：守卫 APPROVED → EXECUTING，同时 exec_batch_no 自增 */
    int markExecuting(@Param("id") Long id);

    /** 执行收尾：守卫 EXECUTING → SUCCESS/FAILED，同时置 executed_at 与 error_msg */
    int markExecuted(@Param("id") Long id,
                     @Param("success") boolean success,
                     @Param("errorMsg") String errorMsg);

    /** 重新提审：守卫 FAILED → PENDING，审批计数清零、submitted_at 重置；exec_batch_no 保留累计 */
    int markResubmitted(@Param("id") Long id);

    /**
     * 重新提审并修改语句：把新的判定快照（标题/原因/等级/审批要求）写回工单。
     *
     * <p>守卫 {@code status='PENDING'}：本方法在 {@link #markResubmitted} 之后、
     * 同一事务内调用，状态不符说明并发已变，不该覆盖别人的改动。
     *
     * @return 受影响行数（0 = 状态冲突）
     */
    int updateResubmitContent(@Param("id") Long id,
                              @Param("title") String title,
                              @Param("reason") String reason,
                              @Param("stmtClass") String stmtClass,
                              @Param("minApprovers") Integer minApprovers,
                              @Param("requireOwner") Boolean requireOwner,
                              @Param("estAffectedRows") Long estAffectedRows,
                              @Param("estScanRows") Long estScanRows,
                              @Param("isFullTable") Boolean isFullTable,
                              @Param("dangerSnapshot") String dangerSnapshot,
                              @Param("approverCount") Integer approverCount);

    /** 删除工单（仅草稿删除用：物理删除，先写审计再删） */
    int deleteById(@Param("id") Long id);

    /**
     * <b>卡死工单恢复</b>：把所有停留在 {@code EXECUTING} 的工单强制落 {@code FAILED}。
     *
     * <p>为什么需要它：执行是「先置 EXECUTING，再连目标库，最后落终态」的三段式，
     * 中间任何一步被硬中断（JVM 崩溃、重启、落终态语句报错）都会把工单永久卡在 EXECUTING ——
     * 此时取消（仅允许 PENDING/APPROVED）、重新提审（仅允许 FAILED）、再执行（仅允许 APPROVED）
     * 全部不可用，工单彻底变成死数据。
     *
     * <p>转成 FAILED 后提交人可走「重新提审」自救，会签重置、批次号保留，符合状态机语义。
     *
     * @param errorMsg 写入 {@code error_msg} 的中断原因（需可读，便于提交人判断下一步）
     * @return 被恢复的工单数
     */
    int recoverStuckExecuting(@Param("errorMsg") String errorMsg);
}
