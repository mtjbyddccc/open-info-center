package cn.infocenter.mapper;

import cn.infocenter.domain.entity.PolicyApprovalMatrix;
import cn.infocenter.domain.enums.DsTier;
import cn.infocenter.domain.enums.StmtClass;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code policy_approval_matrix} 数据访问 —— 「库分级 × 语句类别 → 审批人数」矩阵。
 *
 * <p>SQL 全部写在 {@code resources/mapper/PolicyApprovalMatrixMapper.xml}（显式 SQL，可审计）。
 */
public interface PolicyApprovalMatrixMapper {

    /**
     * 按分级与语句类别取矩阵行（唯一键 {@code uk_tier_class}，至多一行）。
     *
     * <p>只取 {@code enabled=1} 的行——停用行判定时跳过（跳过后按「缺配置 fail-safe 判 2 人 + Owner」处理）。
     *
     * @return 命中的矩阵行；未配置返回 {@code null}
     */
    PolicyApprovalMatrix selectByTierAndClass(@Param("dsTier") DsTier dsTier,
                                              @Param("stmtClass") StmtClass stmtClass);

    /** 全部矩阵行（管理台视图用，按 tier、class 排序） */
    List<PolicyApprovalMatrix> selectAll();

    /** 按主键查询（管理台逐行修改前的读取） */
    PolicyApprovalMatrix selectById(@Param("id") Long id);

    /**
     * 逐行修改矩阵（契约 `05-admin.md` §6.2）。
     *
     * <p>{@code ds_tier} / {@code stmt_class} <b>不可改</b>：唯一键 {@code uk_tier_class}
     * 的组合变更等于删行重建，不提供该能力。
     *
     * @return 受影响行数
     */
    int update(@Param("m") PolicyApprovalMatrix m);
}
