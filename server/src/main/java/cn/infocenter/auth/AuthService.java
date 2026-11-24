package cn.infocenter.auth;

import cn.infocenter.audit.AuditService;
import cn.infocenter.auth.dto.PasswordLoginRequest;
import cn.infocenter.auth.dto.RefreshRequest;
import cn.infocenter.auth.dto.TokenResponse;
import cn.infocenter.auth.dto.UserProfile;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.AuthProperties;
import cn.infocenter.config.InfocenterProperties;
import cn.infocenter.config.JwtProperties;
import cn.infocenter.domain.entity.SysRole;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.enums.UserStatus;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.mapper.SysUserRoleMapper;
import cn.infocenter.security.ClientVersion;
import cn.infocenter.security.JwtService;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RolePermService;
import cn.infocenter.security.RolePerms;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 认证域业务逻辑：账号密码登录、静默续期、登出、档案加载。
 *
 * <p>会话语义（本次会话的关键决策）：
 * <ul>
 *   <li><b>无状态 JWT</b>：服务端不落会话表（D15 瘦身）；</li>
 *   <li><b>静默续期</b>：客户端运行期间每 30 分钟换一次访问令牌，用户无感；</li>
 *   <li><b>App 关闭即销毁凭证</b>：由客户端保证（令牌只在内存）；</li>
 *   <li><b>禁用即时生效</b>：每次请求校验 {@code sys_user.status}，不等令牌过期。</li>
 * </ul>
 *
 * <p><b>不建账号、不改口令</b>：账号与口令由源系统（OA / kpi-360）维护，
 * 本服务只做 BCrypt 比对。原「企微扫码 + 首次登录建档」链路已于 2026-11-12 移除。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final JwtService jwtService;
    private final AuditService auditService;
    private final AuthProperties authProps;
    private final InfocenterProperties infocenterProps;
    private final JwtProperties jwtProps;
    private final LoginAttemptService loginAttemptService;
    private final PasswordVerifier passwordVerifier;
    /** 角色 → 权限点解析（以 sys_role_permission 为准，支持自定义角色） */
    private final RolePermService rolePermService;

    public AuthService(SysUserMapper sysUserMapper,
                       SysUserRoleMapper sysUserRoleMapper,
                       JwtService jwtService,
                       AuditService auditService,
                       AuthProperties authProps,
                       InfocenterProperties infocenterProps,
                       JwtProperties jwtProps,
                       LoginAttemptService loginAttemptService,
                       PasswordVerifier passwordVerifier,
                       RolePermService rolePermService) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.authProps = authProps;
        this.infocenterProps = infocenterProps;
        this.jwtProps = jwtProps;
        this.loginAttemptService = loginAttemptService;
        this.passwordVerifier = passwordVerifier;
        this.rolePermService = rolePermService;
    }

    // ------------------------------------------------------------------
    // 账号密码登录
    // ------------------------------------------------------------------

    /**
     * 账号密码登录（内网部署主路径）。
     *
     * <p><b>口令全程不明文比较</b>：共享表 {@code sys_user.password} 存的就是 BCrypt 密文
     * （与参考项目 kpi-360 一致，初始口令 {@code 123456} 在库里也是密文），
     * 登录直接 {@code BCrypt.checkpw} 比对。本系统 Phase 1 不提供改密接口，
     * 因此<b>只读不改写</b>该列，改密仍由源系统负责。
     *
     * <p>防暴力破解：同一账号连续失败达到 {@code max-login-attempts} 次后锁定
     * {@code lock-minutes} 分钟（内存计数，见 {@link LoginAttemptService} 的边界说明）。
     *
     * <p>账号枚举防护：
     * <ul>
     *   <li>「用户不存在」与「密码错」返回<b>同一提示</b>（{@code 40105}）；</li>
     *   <li>账号不存在/无口令时也会跑一次 BCrypt（{@link PasswordVerifier#burnTime}），抹平耗时差异。</li>
     * </ul>
     *
     * @param req 账号 + 明文口令 + 客户端版本
     * @param ip  客户端 IP（写审计）
     */
    public TokenResponse loginByPassword(PasswordLoginRequest req, String ip) {
        String username = req.username().trim();

        // ① 锁定期内直接拒绝：放在查库之前，避免被用来探测账号是否存在
        if (loginAttemptService.isLocked(username)) {
            long remainSec = loginAttemptService.remainingLockSeconds(username);
            long mins = Math.max(1, (remainSec + 59) / 60);
            auditService.loginFail(username, "账号处于登录锁定期", ip, req.clientVersion());
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS,
                    "密码错误次数过多，账号已锁定，请 " + mins + " 分钟后再试");
        }

        SysUser user = sysUserMapper.selectByUsername(username);

        // ② 账号不存在：跑一次 BCrypt 抹平时序，不做任何明文比较
        if (user == null) {
            passwordVerifier.burnTime(req.password());
            throw rejectLogin(username, ip, req.clientVersion());
        }

        // ③ 取共享表里的 BCrypt 密文直接比对（kpi-360 口径）
        String stored = sysUserMapper.selectPasswordByUsername(username);
        if (stored == null || stored.isEmpty()) {
            passwordVerifier.burnTime(req.password());
            log.warn("账号 {} 在 sys_user.password 无口令值，拒绝登录。", username);
            throw rejectLogin(username, ip, req.clientVersion());
        }
        if (!passwordVerifier.matches(req.password(), stored)) {
            throw rejectLogin(username, ip, req.clientVersion());
        }

        // ④ 账号状态与版本强控（失败也留痕）
        try {
            ensureActive(user);
            checkClientVersion(req.clientVersion());
        } catch (BizException e) {
            auditService.loginFail(username, e.getMessage(), ip, req.clientVersion());
            throw e;
        }

        // ⑤ 成功：清零计数 → 签发令牌 → 写审计
        loginAttemptService.onSuccess(username);
        sysUserMapper.updateLastLoginAt(user.getId(), LocalDateTime.now());
        TokenResponse response = issueTokens(user, req.clientVersion());
        auditService.login(loginUserOf(user, req.clientVersion()), ip, req.clientVersion(),
                "账号密码登录成功");
        log.info("密码登录成功：username={} name={} roles={}",
                user.getUsername(), user.getName(), roleCodesOf(user.getId()));
        return response;
    }

    /**
     * 统一的登录失败处理：累加失败计数 + 写审计 + 返回 40105。
     *
     * <p>「用户不存在」「无凭据」「口令错」三种情况文案<b>完全一致</b>，不泄露账号是否存在。
     * 文案里带剩余次数，方便合法用户知道还有几次机会。
     */
    private BizException rejectLogin(String username, String ip, String clientVersion) {
        loginAttemptService.onFailure(username);
        int used = loginAttemptService.failureCount(username);
        int left = Math.max(0, authProps.getMaxLoginAttempts() - used);
        // 审计只记账号与结论，绝不记口令 / 哈希
        auditService.loginFail(username, "账号或密码错误", ip, clientVersion);
        log.warn("密码登录失败：username={} 已失败={} 剩余={} ip={}", username, used, left, ip);
        String msg = left > 0
                ? "用户名或密码错误（再错 " + left + " 次将锁定账号）"
                : "用户名或密码错误，账号已锁定，请 " + authProps.getLockMinutes() + " 分钟后再试";
        return new BizException(ErrorCode.LOGIN_FAILED, msg);
    }

    // ------------------------------------------------------------------
    // 静默续期
    // ------------------------------------------------------------------

    /**
     * 静默续期：用刷新令牌换一对新令牌。
     *
     * <p>续期时<b>重新从库里取角色与权限</b> —— 角色被回收后，
     * 旧令牌续不出新权限。
     */
    public TokenResponse refresh(RefreshRequest req, String ip) {
        Long userId = jwtService.parseRefreshToken(req.refreshToken());
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.REFRESH_TOKEN_INVALID, "账号不存在，请重新扫码登录");
        }
        ensureActive(user);
        checkClientVersion(req.clientVersion());
        return issueTokens(user, req.clientVersion());
    }

    /** 登出：服务端无状态，仅记审计（凭证销毁由客户端负责） */
    public void logout(LoginUser user, String ip, String clientVersion) {
        auditService.logout(user, ip, clientVersion);
    }

    // ------------------------------------------------------------------
    // 档案
    // ------------------------------------------------------------------

    /** 加载用户档案（含角色与权限点） */
    public UserProfile loadProfile(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        return buildProfile(user, rolesOf(userId));
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private TokenResponse issueTokens(SysUser user, String clientVersion) {
        List<SysRole> roles = rolesOf(user.getId());
        LoginUser loginUser = loginUserOf(user, clientVersion, roles);
        String accessToken = jwtService.issueAccessToken(loginUser);
        String refreshToken = jwtService.issueRefreshToken(user.getId());
        return new TokenResponse(
                accessToken,
                refreshToken,
                "Bearer",
                jwtProps.getAccessTokenTtlSeconds(),
                buildProfile(user, roles));
    }

    private LoginUser loginUserOf(SysUser user, String clientVersion) {
        return loginUserOf(user, clientVersion, rolesOf(user.getId()));
    }

    private LoginUser loginUserOf(SysUser user, String clientVersion, List<SysRole> roles) {
        List<String> roleCodes = roleCodesOf(roles);
        // 权限点以库（sys_role_permission）为准，自定义角色才能生效
        Set<String> perms = rolePermService.permsOf(roleCodes);
        return new LoginUser(
                user.getId(),
                user.getUsername(),
                user.getName(),
                user.getDeptName(),
                user.getCenterName(),
                roleCodes,
                List.copyOf(perms),
                clientVersion);
    }

    private UserProfile buildProfile(SysUser user, List<SysRole> roles) {
        List<String> roleCodes = roleCodesOf(roles);
        List<String> roleTxtList = new ArrayList<>();
        for (SysRole role : roles) {
            // 优先用库里的显示名（自定义角色必须如此），内置角色名作为兜底
            String name = role.getRoleName();
            roleTxtList.add(name == null || name.isBlank()
                    ? RolePerms.roleName(role.getRoleCode())
                    : name);
        }
        return new UserProfile(
                user.getWecomUserid(),
                user.getName(),
                user.getDeptName(),
                String.join("、", roleTxtList),
                highestRole(roleCodes),
                roleCodes,
                List.copyOf(rolePermService.permsOf(roleCodes)),
                infocenterProps.getMinClientVersion());
    }

    /** 用户持有的角色（含显示名，供档案与审计使用） */
    private List<SysRole> rolesOf(Long userId) {
        List<SysRole> roles = sysUserRoleMapper.selectRolesByUserId(userId);
        return roles == null ? List.of() : roles;
    }

    private static List<String> roleCodesOf(List<SysRole> roles) {
        return roles.stream().map(SysRole::getRoleCode).toList();
    }

    /** 用户持有的角色 code 列表 */
    public List<String> roleCodesOf(Long userId) {
        return roleCodesOf(rolesOf(userId));
    }

    /** 最高角色（ADMIN &gt; AUDITOR &gt; USER），供客户端单值判断 */
    private String highestRole(List<String> roleCodes) {
        if (roleCodes.contains(RolePerms.ROLE_ADMIN)) {
            return RolePerms.ROLE_ADMIN;
        }
        if (roleCodes.contains(RolePerms.ROLE_AUDITOR)) {
            return RolePerms.ROLE_AUDITOR;
        }
        if (roleCodes.contains(RolePerms.ROLE_USER)) {
            return RolePerms.ROLE_USER;
        }
        return "";
    }

    /** 账号状态校验 —— 禁用 / 离职一律拒绝登录 */
    private void ensureActive(SysUser user) {
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BizException(ErrorCode.USER_DISABLED,
                    "账号状态为「" + user.getStatus().getDesc() + "」，请联系管理员");
        }
    }

    /** 版本强控 */
    private void checkClientVersion(String clientVersion) {
        if (ClientVersion.isLowerThan(clientVersion, infocenterProps.getMinClientVersion())) {
            // 带上结构化策略：客户端据此弹「强制升级」窗并直接给出下载地址，
            // 只靠一句 msg 的话用户被拦下来也不知道该升到哪个版本、去哪下
            throw new BizException(ErrorCode.CLIENT_VERSION_TOO_LOW,
                    "客户端版本过低（当前 " + (clientVersion == null ? "未知" : clientVersion)
                            + "，最低要求 " + infocenterProps.getMinClientVersion() + "），请升级后再登录")
                    .withData(infocenterProps.versionPolicyData(clientVersion));
        }
    }
}
