package cn.infocenter.auth;

import cn.infocenter.audit.AuditService;
import cn.infocenter.auth.dto.ExchangeRequest;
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
 * 认证域业务逻辑：建档、票据换发、静默续期、登出、档案加载。
 *
 * <p>会话语义（本次会话的关键决策）：
 * <ul>
 *   <li><b>无状态 JWT</b>：服务端不落会话表（D15 瘦身）；</li>
 *   <li><b>静默续期</b>：客户端运行期间每 30 分钟换一次访问令牌，用户无感；</li>
 *   <li><b>App 关闭即销毁凭证</b>：由客户端保证（令牌只在内存）；</li>
 *   <li><b>禁用即时生效</b>：每次请求校验 {@code sys_user.status}，不等令牌过期。</li>
 * </ul>
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final WeComClient weComClient;
    private final LoginTicketService ticketService;
    private final JwtService jwtService;
    private final AuditService auditService;
    private final AuthProperties authProps;
    private final InfocenterProperties infocenterProps;
    private final JwtProperties jwtProps;

    public AuthService(SysUserMapper sysUserMapper,
                       SysUserRoleMapper sysUserRoleMapper,
                       WeComClient weComClient,
                       LoginTicketService ticketService,
                       JwtService jwtService,
                       AuditService auditService,
                       AuthProperties authProps,
                       InfocenterProperties infocenterProps,
                       JwtProperties jwtProps) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.weComClient = weComClient;
        this.ticketService = ticketService;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.authProps = authProps;
        this.infocenterProps = infocenterProps;
        this.jwtProps = jwtProps;
    }

    // ------------------------------------------------------------------
    // 企微回调
    // ------------------------------------------------------------------

    /**
     * 处理企微 OAuth 回调：用授权码换用户身份、建档、签发一次性票据。
     *
     * @param code 企微授权码
     * @return 一次性登录票据
     */
    @Transactional
    public String handleWeComCallback(String code) {
        WeComUserInfo info = weComClient.fetchUserByCode(code);
        SysUser user = resolveOrCreateUser(info);
        ensureActive(user);
        return ticketService.issue(user.getId(), user.getWecomUserid());
    }

    /**
     * 查出用户，不存在则首次登录自动建档，并同步企微资料。
     *
     * <p>建档是「首次登录自动同步姓名部门」需求的落地（FR-1.2 / FR-1.5）。
     * 登录匹配键为 {@code username}（旧表登录名列，唯一）。
     */
    private SysUser resolveOrCreateUser(WeComUserInfo info) {
        SysUser existing = sysUserMapper.selectByUsername(info.wecomUserid());
        if (existing != null) {
            syncProfileIfNeeded(existing, info);
            return existing;
        }
        if (!authProps.isAutoCreateUser()) {
            throw new BizException(ErrorCode.PERM_DENIED,
                    "账号尚未开通，请联系管理员在管理台创建后再登录");
        }
        SysUser fresh = SysUser.builder()
                .username(info.wecomUserid())
                .wecomUserid(info.wecomUserid())
                .name(info.name() != null && !info.name().isBlank() ? info.name() : info.wecomUserid())
                .deptId(info.deptId())
                .deptName(info.deptName())
                .email(info.email())
                .mobile(info.mobile())
                .avatarUrl(info.avatarUrl())
                .status(UserStatus.ACTIVE)
                .build();
        sysUserMapper.insert(fresh);
        log.info("首次登录自动建档：username={} name={}", fresh.getUsername(), fresh.getName());
        return fresh;
    }

    /** 同步企微资料（只覆盖非空字段；全空则跳过，避免生成空 SET 子句） */
    private void syncProfileIfNeeded(SysUser user, WeComUserInfo info) {
        SysUser patch = SysUser.builder()
                .id(user.getId())
                .name(info.name())
                .deptId(info.deptId())
                .deptName(info.deptName())
                .email(info.email())
                .mobile(info.mobile())
                .avatarUrl(info.avatarUrl())
                .build();
        boolean any = patch.getName() != null || patch.getDeptId() != null || patch.getDeptName() != null
                || patch.getEmail() != null || patch.getMobile() != null || patch.getAvatarUrl() != null;
        if (any) {
            sysUserMapper.syncProfile(patch);
        }
    }

    // ------------------------------------------------------------------
    // 票据换发 / 续期
    // ------------------------------------------------------------------

    /**
     * 用一次性票据换发令牌。
     *
     * @param req 票据 + 客户端版本
     * @param ip  客户端 IP
     */
    public TokenResponse exchange(ExchangeRequest req, String ip) {
        Long userId = ticketService.consume(req.ticket());
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.USER_DISABLED, "账号不存在，请重新登录");
        }
        ensureActive(user);
        checkClientVersion(req.clientVersion());
        sysUserMapper.updateLastLoginAt(user.getId(), LocalDateTime.now());
        TokenResponse response = issueTokens(user, req.clientVersion());
        auditService.login(loginUserOf(user, req.clientVersion()), ip, req.clientVersion());
        return response;
    }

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
        return buildProfile(user, roleCodesOf(userId));
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private TokenResponse issueTokens(SysUser user, String clientVersion) {
        List<String> roleCodes = roleCodesOf(user.getId());
        LoginUser loginUser = loginUserOf(user, clientVersion, roleCodes);
        String accessToken = jwtService.issueAccessToken(loginUser);
        String refreshToken = jwtService.issueRefreshToken(user.getId());
        return new TokenResponse(
                accessToken,
                refreshToken,
                "Bearer",
                jwtProps.getAccessTokenTtlSeconds(),
                buildProfile(user, roleCodes));
    }

    private LoginUser loginUserOf(SysUser user, String clientVersion) {
        return loginUserOf(user, clientVersion, roleCodesOf(user.getId()));
    }

    private LoginUser loginUserOf(SysUser user, String clientVersion, List<String> roleCodes) {
        Set<String> perms = RolePerms.permsOf(roleCodes);
        return new LoginUser(
                user.getId(),
                user.getUsername(),
                user.getName(),
                user.getDeptName(),
                roleCodes,
                List.copyOf(perms),
                clientVersion);
    }

    private UserProfile buildProfile(SysUser user, List<String> roleCodes) {
        List<String> roleTxtList = new ArrayList<>();
        for (String code : roleCodes) {
            roleTxtList.add(RolePerms.roleName(code));
        }
        return new UserProfile(
                user.getWecomUserid(),
                user.getName(),
                user.getDeptName(),
                String.join("、", roleTxtList),
                highestRole(roleCodes),
                roleCodes,
                List.copyOf(RolePerms.permsOf(roleCodes)),
                infocenterProps.getMinClientVersion());
    }

    /** 用户持有的角色 code 列表 */
    public List<String> roleCodesOf(Long userId) {
        List<SysRole> roles = sysUserRoleMapper.selectRolesByUserId(userId);
        if (roles == null) {
            return List.of();
        }
        return roles.stream().map(SysRole::getRoleCode).toList();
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
            throw new BizException(ErrorCode.CLIENT_VERSION_TOO_LOW,
                    "客户端版本过低（当前 " + (clientVersion == null ? "未知" : clientVersion)
                            + "，最低要求 " + infocenterProps.getMinClientVersion() + "），请升级后再登录");
        }
    }
}
