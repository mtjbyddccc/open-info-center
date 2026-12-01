package cn.infocenter.mapper;

import cn.infocenter.domain.entity.DsAuditor;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code ds_auditor} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/DsAuditorMapper.xml}（显式 SQL，可审计）。
 *
 * <p>本表是数据源的<b>审批候选池</b>，不是固定审批组：提单人从池中勾选，
 * 勾选人数 ≥ 审批矩阵的 {@code min_approvers} 才允许提交。
 */
public interface DsAuditorMapper {

    /** 查询某数据源的全部候选审核人（含已停用） */
    List<DsAuditor> selectByDsId(@Param("dsId") Long dsId);

    /** 查询某数据源的在用候选审核人（is_active = 1） */
    List<DsAuditor> selectActiveByDsId(@Param("dsId") Long dsId);

    /** 按数据源 + 用户查询（唯一键 uk_ds_user） */
    DsAuditor selectByDsIdAndUser(@Param("dsId") Long dsId, @Param("userId") Long userId);

    /**
     * 新增候选审核人。
     *
     * @return 受影响行数
     */
    int insert(@Param("auditor") DsAuditor auditor);

    /**
     * 更新候选审核人（改审核人类型 / 启用状态，动态更新非空字段）。
     */
    int update(@Param("auditor") DsAuditor auditor);

    /**
     * 移除候选审核人（物理删除）。
     *
     * @return 受影响行数
     */
    int deleteById(@Param("id") Long id);

    // ==================================================================
    // 平台级候选池（V16：ds_id=0 约定，不挂库）
    // ==================================================================

    /** 按类型查平台级池的在用成员（is_active=1；kind = OPSAUDIT / CALIBER） */
    List<DsAuditor> selectActivePlatformPool(@Param("kind") String kind);

    /** 某用户是否在某平台级池的在用成员中 */
    DsAuditor selectPlatformPoolMember(@Param("kind") String kind, @Param("userId") Long userId);
}
