package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.DsTier;
import cn.infocenter.domain.enums.StmtClass;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 审批策略矩阵（{@code policy_approval_matrix}）—— 「库分级 × 语句类别 → 需要几个人审批」。
 *
 * <p>矩阵即策略（D1/D6）：判定内核按 {@code (dsTier, stmtClass)} 等值查询唯一行
 * （{@code uk_tier_class}），得出 {@code minApprovers}（0=免审批 / 1=单人 / ≥2=会签）
 * 与 {@code requireOwner}（L3 核心生产库要求审批人里至少 1 名数据 Owner）。
 *
 * <p><b>判定快照不受矩阵改动影响</b>：矩阵改了只影响新提交的工单，
 * 已提工单的 {@code stmtClass / minApprovers / requireOwner} 是提交时快照，不回溯重算。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PolicyApprovalMatrix {

    /** 主键 */
    private Long id;

    /** 数据源分级 L1 开发 / L2 一般 / L3 核心生产（数字越大越敏感） */
    private DsTier dsTier;

    /** 语句类别 READ_ONLY / NORMAL / HIGH_RISK */
    private StmtClass stmtClass;

    /** 所需审批人数下限：0=免审批 1=单人 ≥2=多人会签 */
    private Integer minApprovers;

    /** 是否必须含 1 名数据 Owner（L3 核心生产库） */
    private Boolean requireOwner;

    /** 提单后是否企微通知审核人 */
    private Boolean notifyAuditors;

    /** 停用行判定时跳过 */
    private Boolean enabled;

    /** 最近修改人 */
    private Long updatedBy;

    private LocalDateTime updatedAt;
}
