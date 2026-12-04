package cn.infocenter.audit;

import cn.infocenter.domain.entity.AuditChangeLog;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.AuditSource;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.mapper.AuditChangeLogMapper;
import cn.infocenter.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 审计写入服务。
 *
 * <p><b>审计表是 append-only</b>：本服务只提供 INSERT，没有任何 UPDATE / DELETE 通道。
 * 数据库侧的账号权限也应收紧到「审计表仅 INSERT / SELECT」——
 * 应用层不写 UPDATE/DELETE 只是一半，另一半靠 DB 账号权限。
 *
 * <p>审计写入失败<b>不能</b>让业务请求失败（否则审计成了业务的单点依赖），
 * 因此这里捕获异常并记 ERROR 日志，由运维监控告警。
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditChangeLogMapper changeLogMapper;

    public AuditService(AuditChangeLogMapper changeLogMapper) {
        this.changeLogMapper = changeLogMapper;
    }

    // ------------------------------------------------------------------
    // 登录域（category = LOGIN）
    // ------------------------------------------------------------------

    /** 登录成功（默认文案：账号密码登录） */
    public void login(LoginUser user, String ip, String clientVersion) {
        login(user, ip, clientVersion, "账号密码登录成功");
    }

    /**
     * 登录成功（自定义登录方式文案）。
     *
     * @param detail 如「账号密码登录成功」「企微扫码登录成功」
     */
    public void login(LoginUser user, String ip, String clientVersion, String detail) {
        AuditChangeLog entry = base(AuditCategory.LOGIN, AuditAction.LOGIN, AuditSource.SERVER);
        entry.setUserId(user.userId());
        entry.setUserName(user.name());
        entry.setDeptName(user.deptName());
        entry.setOperatorRole(operatorRoleOf(user));
        entry.setIp(ip);
        entry.setClientVersion(clientVersion);
        entry.setDetail(detail);
        write(entry);
    }

    /** 主动登出 */
    public void logout(LoginUser user, String ip, String clientVersion) {
        AuditChangeLog entry = base(AuditCategory.LOGIN, AuditAction.LOGOUT, AuditSource.SERVER);
        entry.setUserId(user.userId());
        entry.setUserName(user.name());
        entry.setDeptName(user.deptName());
        entry.setOperatorRole(operatorRoleOf(user));
        entry.setIp(ip);
        entry.setClientVersion(clientVersion);
        entry.setDetail("用户主动登出");
        write(entry);
    }

    /**
     * 登录失败。
     *
     * <p>此时往往拿不到用户身份（口令错误 / 令牌无效 / 账号未建档），
     * 因此 {@code userId} 留空，只记录可获得的信息。
     *
     * <p>⚠️ {@code reason} 必须是已脱敏的固定文案，<b>绝不能拼接口令或哈希</b>。
     */
    public void loginFail(String account, String reason, String ip, String clientVersion) {
        AuditChangeLog entry = base(AuditCategory.LOGIN, AuditAction.LOGIN_FAIL, AuditSource.SERVER);
        entry.setUserName(account);
        entry.setOperatorRole(OperatorRole.SYSTEM);
        entry.setIp(ip);
        entry.setClientVersion(clientVersion);
        entry.setDetail(reason);
        write(entry);
    }

    // ------------------------------------------------------------------
    // 通用写入
    // ------------------------------------------------------------------

    /** 写一条变更日志（category / action 由调用方决定） */
    public void record(AuditCategory category, String action, AuditBizType bizType, Long bizId,
                       String bizNo, Long userId, String userName, String deptName,
                       OperatorRole operatorRole, String detail, String ip, String clientVersion) {
        AuditChangeLog entry = base(category, action, AuditSource.SERVER);
        entry.setBizType(bizType);
        entry.setBizId(bizId);
        entry.setBizNo(bizNo);
        entry.setUserId(userId);
        entry.setUserName(userName);
        entry.setDeptName(deptName);
        entry.setOperatorRole(operatorRole);
        entry.setDetail(detail);
        entry.setIp(ip);
        entry.setClientVersion(clientVersion);
        write(entry);
    }

    // ------------------------------------------------------------------
    // 配置变更（DATASOURCE / POLICY / AUDITOR 等）
    // ------------------------------------------------------------------

    /**
     * 写一条<b>带前后值</b>的配置变更日志。
     *
     * <p>与 {@link #record} 的区别：这里能落 {@code from_value / to_value / extra} 三列。
     * 分级变更（{@code TIER_CHANGE}）靠 from/to 回答「从哪一级改到哪一级」，
     * 策略矩阵翻动靠 {@code extra} 记「哪些字段从什么改成了什么」——
     * 只写一句 detail 的话，事后追查无法还原具体差异。
     *
     * @param dsId  涉及的数据源，可空（策略矩阵行没有具体库）
     * @param extra 扩展明细，建议 JSON 字符串
     */
    public void recordConfig(AuditCategory category, String action, AuditBizType bizType,
                             Long bizId, String bizNo, Long dsId, String dsName,
                             String fromValue, String toValue, String detail, String extra,
                             LoginUser operator) {
        AuditChangeLog entry = base(category, action, AuditSource.SERVER);
        entry.setBizType(bizType);
        entry.setBizId(bizId);
        entry.setBizNo(bizNo);
        entry.setDsId(dsId);
        entry.setDsName(dsName);
        entry.setFromValue(fromValue);
        entry.setToValue(toValue);
        entry.setDetail(detail);
        entry.setExtra(extra);
        if (operator != null) {
            entry.setUserId(operator.userId());
            entry.setUserName(operator.name());
            entry.setDeptName(operator.deptName());
            entry.setOperatorRole(operatorRoleOf(operator));
            entry.setClientVersion(operator.clientVersion());
        }
        write(entry);
    }

    // ------------------------------------------------------------------
    // 工单流转（category = TICKET，兼工单时间线数据源）
    // ------------------------------------------------------------------

    /**
     * 写一条工单流转日志 —— 工单详情页时间线的数据源（D15：流转日志并入审计表）。
     *
     * <p>与通用 {@link #record} 的差别：
     * <ul>
     *   <li>{@code seqNo} 在<b>同一工单内递增</b>（现有写入固定为 1，时间线排序需要流水号）；</li>
     *   <li>{@code fromValue / toValue} 记录状态迁移（REVOKE 类事件 from=to=当前状态）；</li>
     *   <li>附带 {@code dsId / dsName} 快照，审计页可直接按数据源筛。</li>
     * </ul>
     *
     * <p>写入失败同样不抛（append-only 审计不拖累业务）；seqNo 计数失败时兜底 1，
     * 时间线仍有 {@code event_time} 升序兜底排序。
     *
     * @param ticket   工单（取 id / ticketNo / dsId / dsName 快照）
     * @param action   动作字面值（AuditAction.SUBMIT / APPROVE / REJECT / SKIP / CANCEL / EXECUTE / …）
     * @param from     迁移前状态（无状态语义的事件传 {@code null}）
     * @param to       迁移后状态
     * @param userId   操作人（系统动作传 {@code null}）
     * @param userName 操作人姓名快照
     * @param deptName 操作人部门快照
     * @param role     操作人当时角色（系统动作传 {@link OperatorRole#SYSTEM}）
     * @param detail   审批意见 / 驳回原因 / 断点信息
     */
    public void recordTicket(cn.infocenter.domain.entity.Ticket ticket, String action,
                             cn.infocenter.domain.enums.TicketStatus from,
                             cn.infocenter.domain.enums.TicketStatus to,
                             Long userId, String userName, String deptName,
                             OperatorRole role, String detail) {
        AuditChangeLog entry = base(AuditCategory.TICKET, action, AuditSource.SERVER);
        entry.setBizType(AuditBizType.TICKET);
        entry.setBizId(ticket.getId());
        entry.setBizNo(ticket.getTicketNo());
        entry.setTicketBizType(ticket.getBizType());
        entry.setSeqNo(nextTicketSeq(ticket.getId()));
        entry.setUserId(userId);
        entry.setUserName(userName);
        entry.setDeptName(deptName);
        entry.setOperatorRole(role);
        entry.setDsId(ticket.getDsId());
        entry.setDsName(ticket.getDsNameSnapshot());
        entry.setFromValue(from == null ? null : from.name());
        entry.setToValue(to == null ? null : to.name());
        entry.setDetail(detail);
        write(entry);
    }

    /** 工单内流水号 = 该工单已有 TICKET 流转日志条数 + 1（计数失败兜底 1，append-only 不重排） */
    private int nextTicketSeq(Long ticketId) {
        try {
            long n = changeLogMapper.countByConditions(
                    AuditCategory.TICKET, null, AuditBizType.TICKET, ticketId, null, null, null, null);
            return (int) Math.min(n + 1, Integer.MAX_VALUE);
        } catch (Exception e) {
            log.warn("工单流转序号计数失败，回退 1：{}", e.getMessage());
            return 1;
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private AuditChangeLog base(AuditCategory category, String action, AuditSource source) {
        AuditChangeLog entry = new AuditChangeLog();
        entry.setEventTime(LocalDateTime.now());
        entry.setCategory(category);
        entry.setAction(action);
        entry.setSource(source);
        entry.setSeqNo(1);
        return entry;
    }

    /** 写入（失败不抛，避免审计拖累业务） */
    private void write(AuditChangeLog entry) {
        try {
            changeLogMapper.insert(entry);
        } catch (Exception e) {
            log.error("审计写入失败：category={} action={} bizNo={} 原因={}",
                    entry.getCategory(), entry.getAction(), entry.getBizNo(), e.getMessage(), e);
        }
    }

    /** 由登录用户的角色推导 operator_role */
    private OperatorRole operatorRoleOf(LoginUser user) {
        List<String> roles = user.roles();
        if (roles == null || roles.isEmpty()) {
            return OperatorRole.USER;
        }
        if (roles.contains("ADMIN")) {
            return OperatorRole.ADMIN;
        }
        if (roles.contains("AUDITOR")) {
            return OperatorRole.AUDITOR;
        }
        return OperatorRole.USER;
    }
}
