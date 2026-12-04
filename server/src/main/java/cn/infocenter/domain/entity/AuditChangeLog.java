package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.AuditSource;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.domain.enums.TicketBizType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 变更日志（{@code audit_change_log}）—— 工单流转、登录登出与各类配置变更的留痕，保留 3 年。
 *
 * <p>★ 本表<b>兼工单流转日志</b>职责（原 {@code ticket_flow} 已并入）：
 * {@code category='TICKET'} 时 {@code action} 取
 * {@code SUBMIT/APPROVE/REJECT/CANCEL/EXECUTE/EXEC_SUCCESS/EXEC_FAIL}，
 * {@code fromValue} = 原状态、{@code toValue} = 新状态、{@code bizId} = 工单 id、
 * {@code seqNo} = 同一工单内的流水号。工单详情页的时间线直接查本表，<b>不用 JOIN</b>。
 *
 * <p><b>仅服务端写入，天然不可绕过</b>（FR-5.1）—— 这是它比查询日志可信的根本原因。
 * {@code category} 与 {@code action} 均为审计检索的主维度，<b>必填</b>；
 * 纯登录事件没有业务对象，{@code bizType} / {@code bizId} 可空。
 *
 * <p><b>关键约束 —— append-only</b>：本表只允许 INSERT 与 SELECT，
 * 应用层<b>绝不提供 UPDATE / DELETE 方法</b>；过期数据靠归档任务清理（先转存冷存储，再删），
 * 保留删除痕迹。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditChangeLog {

    /** 主键 */
    private Long id;

    /** 事件发生时间 */
    private LocalDateTime eventTime;

    /** 事件大类：LOGIN/TICKET/PERMISSION/GRANT/DATASOURCE/POLICY/AUDITOR */
    private AuditCategory category;

    /** 具体动作（取值见 {@link cn.infocenter.domain.enums.AuditAction} 字典） */
    private String action;

    /** 业务对象类型：TICKET/DATASOURCE/CREDENTIAL/USER/ROLE/GRANT/POLICY/AUDITOR */
    private AuditBizType bizType;

    /** 业务主键 */
    private Long bizId;

    /** 业务编号（工单号等） */
    private String bizNo;

    /** 工单业务类型快照（category=TICKET 时写入）：CHANGE/EXPORT/OPS/CALIBER —— 区分工单来自 SQL 工作台 / 导出审批 / 运维审计 / 口径台账 */
    private TicketBizType ticketBizType;

    /** 同一业务单内的流水号（工单流转排序用） */
    private Integer seqNo;

    /** 操作人 */
    private Long userId;

    /** 操作人姓名快照 */
    private String userName;

    /** 操作人部门名称快照 */
    private String deptName;

    /** 操作人当时的角色：USER/AUDITOR/ADMIN/SYSTEM */
    private OperatorRole operatorRole;

    /** 涉及数据源 */
    private Long dsId;

    /** 数据源名称快照 */
    private String dsName;

    /** 变更前（流转日志：原状态） */
    private String fromValue;

    /** 变更后（流转日志：新状态） */
    private String toValue;

    /** 备注 / 意见 */
    private String detail;

    /** 扩展明细（原始 JSON 文本） */
    private String extra;

    /** 客户端 IP */
    private String ip;

    /** 客户端版本 */
    private String clientVersion;

    /** 记录来源 */
    private AuditSource source;

    /** 入库时间 */
    private LocalDateTime createdAt;
}
