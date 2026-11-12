package cn.infocenter.auth;

import cn.infocenter.auth.dto.PasswordLoginRequest;
import cn.infocenter.auth.dto.RefreshRequest;
import cn.infocenter.auth.dto.TokenResponse;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.web.ClientIp;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口 —— 账号密码登录 + 静默续期 + 登出。
 *
 * <pre>
 *  POST /api/v1/auth/login    {username, password, clientVersion}  账号密码登录
 *  POST /api/v1/auth/refresh  {refreshToken, clientVersion}        静默续期（客户端每 30 分钟一次）
 *  POST /api/v1/auth/logout                                        登出（记审计）
 * </pre>
 *
 * <p><b>为何没有扫码登录</b>：本系统部署在内网，网络部不开放外网出口，
 * 企微 OAuth 回跳需要外网可达的域名与可信域名备案，在客户环境不可行。
 * 因此统一走内网统一账号（{@code sys_user.password}，BCrypt）登录。
 *
 * <p>原企微扫码链路（{@code /auth/wecom/callback} + {@code /auth/exchange} +
 * {@code /auth/dev-login}）已于 2026-11-12 全部移除。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /**
     * 账号密码登录（唯一登录入口）。
     *
     * <p>口令比对旧系统共享表 {@code sys_user.password}（BCrypt 密文），本项目不自建密码体系：
     * 不新增密码列、不提供改密接口，账号与口令始终由源系统（OA / kpi-360）维护。
     *
     * <p>无状态 JWT：成功后返回一对令牌，客户端只放内存。
     */
    @PostMapping("/login")
    public ApiResponse<TokenResponse> login(@Valid @RequestBody PasswordLoginRequest request,
                                            HttpServletRequest httpRequest) {
        return ApiResponse.ok(authService.loginByPassword(request, ClientIp.of(httpRequest)));
    }

    /** 静默续期 */
    @PostMapping("/refresh")
    public ApiResponse<TokenResponse> refresh(@Valid @RequestBody RefreshRequest request,
                                               HttpServletRequest httpRequest) {
        return ApiResponse.ok(authService.refresh(request, ClientIp.of(httpRequest)));
    }

    /**
     * 登出。
     *
     * <p>服务端无状态，<b>没有服务端会话可吊销</b> —— 真正的凭证销毁在客户端
     * （清空内存里的令牌）。服务端这一动作只负责留痕。
     */
    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest httpRequest) {
        LoginUser user = CurrentUserHolder.get();
        if (user != null) {
            authService.logout(user, ClientIp.of(httpRequest), user.clientVersion());
        }
        return ApiResponse.ok();
    }
}
