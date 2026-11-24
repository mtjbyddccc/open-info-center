package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.AuditorKind;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 数据源审核人（{@code ds_auditor}）—— 数据源的审批候选池。
 *
 * <p>用途：登记某个数据源「可由谁审」。提单时从候选池中勾选审核人，
 * 勾选人数 ≥ 审批矩阵给出的 {@code min_approvers} 才允许提交；
 * 池中只有一人 → 单人审批，勾选多人 → 会签（全部通过才放行）。
 *
 * <p>关键约束：
 * <ul>
 *   <li>同一数据源下同一用户只允许一条（{@code uk_ds_user}）；</li>
 *   <li>L3 核心生产库的工单除会签外，还必须包含至少一名 {@code auditor_kind='OWNER'}；</li>
 *   <li>{@code isActive}=false 表示该用户已停用，不再作为可选审核人（历史工单仍保留）。</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DsAuditor {

    /** 主键 */
    private Long id;

    /** → ds_datasource.id */
    private Long dsId;

    /** → sys_user.id */
    private Long userId;

    /** AUDITOR 审核人 / OWNER 数据 Owner（L3 核心生产库要求含 Owner） */
    private AuditorKind auditorKind;

    /** 0=停用，不再作为可选审核人 */
    private Boolean isActive;

    /** 创建人（→ sys_user.id） */
    private Long createdBy;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}
