package cn.infocenter.mapper;

import cn.infocenter.domain.entity.OpsOperationLog;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code ops_operation_log} 数据访问 —— 运维操作留痕。
 *
 * <p>SQL 全部写在 {@code resources/mapper/OpsOperationLogMapper.xml}（显式 SQL，可审计）。
 */
public interface OpsOperationLogMapper {

    /** 按来源工单查（防重复物化：审批通过钩子幂等用） */
    OpsOperationLog selectByTicketId(@Param("ticketId") Long ticketId);

    /** 新增（审批通过钩子物化） */
    int insert(OpsOperationLog log);

    /** 分页检索（dsId 可空不过滤；keyword 匹配标题/描述；时间区间按 op_time） */
    List<OpsOperationLog> selectPage(@Param("dsId") Long dsId,
                                     @Param("userId") Long userId,
                                     @Param("keyword") String keyword,
                                     @Param("startTime") String startTime,
                                     @Param("endTime") String endTime,
                                     @Param("offset") int offset,
                                     @Param("size") int size);

    long countPage(@Param("dsId") Long dsId,
                   @Param("userId") Long userId,
                   @Param("keyword") String keyword,
                   @Param("startTime") String startTime,
                   @Param("endTime") String endTime);

    /** 按主键查（详情） */
    OpsOperationLog selectById(@Param("id") Long id);

    /**
     * 全平台持某权限点的用户列表（opsaudit 审核人候选、governance 后续复用）。
     *
     * <p>口径：在职在用（status/deleted 走共享表语义）且其任一角色绑定了该权限点。
     *
     * @return 用户列表（id / username / name / dept_name）
     */
    List<cn.infocenter.domain.entity.SysUser> selectUsersByPerm(@Param("permCode") String permCode);
}
