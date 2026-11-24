package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.UserStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 用户（{@code sys_user}）—— 沿用旧系统的用户表（与其他系统共用，结构不动）。
 *
 * <p><b>列映射（旧表实际结构 → 本实体）</b>：{@code nickname→name}、{@code deptname→deptName}、
 * {@code phone→mobile}、{@code icon→avatarUrl}、{@code status(1/0)+deleted→UserStatus}。
 * 旧表的其余列（username / password / level_id / birthday / job_name 等）本项目<b>不使用</b>，
 * 保持原值不动，由源系统继续维护。
 *
 * <p><b>权限跟随人，不跟随部门（D13）</b>：{@code deptId} / {@code deptName} 是纯属性，
 * 只用于列表展示与审计快照，<b>不参与任何权限计算、不产生任何继承</b>。
 *
 * <p>状态推导规则：{@code deleted=1 → LEFT}（离职）；{@code status=0 → DISABLED}（禁用）；
 * 其余 → {@code ACTIVE}。最近登录时间旧表无对应列，从审计表（LOGIN 事件）反查。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysUser {

    /** 主键 */
    private Long id;

    /** 登录名（旧表 username 列，唯一）—— 登录匹配键 */
    private String username;

    /** 企微 UserID（旧列 wecom_userid）—— 展示 / 审计属性 */
    private String wecomUserid;

    /** 姓名（映射旧列 nickname，企微同步） */
    private String name;

    /** 企微部门 ID（映射旧列 dept_code，UUID 形态）—— 纯属性，不参与权限计算 */
    private String deptId;

    /** 部门名称（映射旧列 deptname）—— 纯属性，不参与权限计算 */
    private String deptName;

    /** 所属中心名（映射旧列 center_name）—— 纯属性；敏感表跨中心判定按本字段比对 */
    private String centerName;

    /** 旧表无此列，恒 null，保留字段位 */
    private String email;

    /** 手机号（映射旧列 phone；PII，审计展示需脱敏） */
    private String mobile;

    /** 头像（映射旧列 icon） */
    private String avatarUrl;

    /** 账号状态（由旧列 status + deleted 推导，写入时拆回两列） */
    private UserStatus status;

    /** 最近登录时间（旧表无对应列，读取恒 null；登录时间以审计表为准） */
    private LocalDateTime lastLoginAt;

    /** 注册时间（旧列 create_time） */
    private LocalDateTime createdAt;

    /** 更新时间（旧列 update_time，ON UPDATE 自动刷新） */
    private LocalDateTime updatedAt;
}
