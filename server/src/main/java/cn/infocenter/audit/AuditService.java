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
