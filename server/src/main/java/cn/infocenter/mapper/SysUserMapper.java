package cn.infocenter.mapper;

import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.enums.UserStatus;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code sys_user} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/SysUserMapper.xml}（显式 SQL，可审计）。
 */
public interface SysUserMapper {

    /** 按主键查询 */
    SysUser selectById(@Param("id") Long id);

    /** 按登录名查询（登录匹配键，旧表 username 列，唯一） */
    SysUser selectByUsername(@Param("username") String username);

    /**
     * 管理台用户分页查询。
     *
     * @param keyword  姓名 / 登录名模糊（null 表示不过滤）
     * @param deptName 部门名模糊
     * @param status   枚举名（ACTIVE/DISABLED/LEFT）
     * @param roleId   持有该角色（通过 EXISTS 子查询）
     * @param hasRole  true = 仅看有角色的；false = 仅看无角色的；null = 不过滤
     * @param hasGrant true = 仅看已授过数据源的；false = 仅看未授权；null = 不过滤
     * @param offset   偏移量
     * @param size     每页条数
     */
    List<SysUser> selectPage(@Param("keyword") String keyword,
                             @Param("deptName") String deptName,
                             @Param("status") String status,
                             @Param("roleId") Long roleId,
                             @Param("hasRole") Boolean hasRole,
                             @Param("hasGrant") Boolean hasGrant,
                             @Param("offset") int offset,
                             @Param("size") int size);

    /** 与 {@link #selectPage} 同条件的总数 */
    long countPage(@Param("keyword") String keyword,
                   @Param("deptName") String deptName,
                   @Param("status") String status,
                   @Param("roleId") Long roleId,
                   @Param("hasRole") Boolean hasRole,
                   @Param("hasGrant") Boolean hasGrant);

    /** 按 ID 批量查询（避免 N+1 取姓名） */
    List<SysUser> selectByIds(@Param("ids") List<Long> ids);

    /**
     * 按姓名（nickname）批量查询在职在用账号（指标台账废弃/删除会签用：
     * metric_master.owner 存的是姓名字符串，需解析回 user id 建工单审批人）。
     */
    List<SysUser> selectByNames(@Param("names") List<String> names);

    /**
     * 选人搜索（V18）：按姓名 / 登录名模糊，只返回在职在用账号，轻量字段。
     *
     * @param keyword 姓名 / 登录名模糊（必传，服务端兜底空串返回空）
     * @param limit   条数上限（服务端钳制 ≤50）
     */
    List<SysUser> searchActive(@Param("keyword") String keyword,
                               @Param("limit") int limit);

    /**
     * 按登录名取口令哈希（{@code password} 列，BCrypt 密文）。
     *
     * <p>与 kpi-360 一致：共享表 {@code sys_user.password} 存的就是 BCrypt
     * （{@code $2a$10$...}，60 字符），登录直接比对即可，<b>无明文、无需另建凭据表</b>。
     *
     * <p>单独一条语句（不进 {@code cols}）：哈希不随列表 / 详情 / 序列化响应泄露。
     *
     * @return BCrypt 哈希；账号不存在或未设口令返回 {@code null}
     */
    String selectPasswordByUsername(@Param("username") String username);

    /** 查询全部用户（管理台列表用） */
    List<SysUser> selectAll();

    /**
     * 首次登录建档。
     *
     * @return 受影响行数
     */
    int insert(SysUser user);

    /**
     * 同步企微资料（姓名 / 部门 / 邮箱 / 手机 / 头像）。
     * 只在字段非空时覆盖，避免企微接口缺字段时把本地已有值抹掉。
     */
    int syncProfile(SysUser user);

    /** 更新最近登录时间 */
    int updateLastLoginAt(@Param("id") Long id, @Param("lastLoginAt") LocalDateTime lastLoginAt);

    /** 更新账号状态（禁用 / 恢复） */
    int updateStatus(@Param("id") Long id, @Param("status") UserStatus status);
}
