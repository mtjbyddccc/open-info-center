package cn.infocenter.auth;

import cn.infocenter.audit.AuditService;
import cn.infocenter.auth.dto.DevLoginRequest;
import cn.infocenter.auth.dto.ExchangeRequest;
import cn.infocenter.auth.dto.RefreshRequest;
import cn.infocenter.auth.dto.TokenResponse;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.common.web.ClientIp;
import cn.infocenter.config.AuthProperties;
import cn.infocenter.config.WeComProperties;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 认证接口。
 *
 * <p>登录闭环：
 * <pre>
 *  ① GET  /api/v1/auth/wecom/callback?code=xxx   企微回调 → 建档 → 302 回客户端（带一次性票据）
 *  ② POST /api/v1/auth/exchange   {ticket}        票据换令牌（一次性，60 秒有效）
 *  ③ POST /api/v1/auth/refresh    {refreshToken}  静默续期（客户端每 30 分钟一次）
 *  ④ POST /api/v1/auth/logout                    登出（记审计）
 *  ⑤ POST /api/v1/auth/dev-login                 本地模拟登录（仅 dev-login-enabled=true 时存在）
 * </pre>
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AuthService authService;
    private final AuditService auditService;
    private final AuthProperties authProps;
    private final WeComProperties weComProps;

    public AuthController(AuthService authService,
                          AuditService auditService,
                          AuthProperties authProps,
                          WeComProperties weComProps) {
        this.authService = authService;
        this.auditService = auditService;
        this.authProps = authProps;
        this.weComProps = weComProps;
    }

    /**
     * 企微 OAuth 回调。
     *
     * <p>用授权码换用户身份 → 查库/建档 → 签发一次性票据 → 302 回客户端自定义协议。
     * 失败时也 302 回客户端（带 {@code error} 参数），让客户端能给出明确提示，
     * 而不是让用户在浏览器里看到一个空白页。
     *
     * <p><b>本地调试</b>：带 {@code format=json} 参数时跳过 302、直接返回
     * {@code {code:0, data:{ticket}}} —— Postman 等工具无法跟随 {@code infocenter://}
     * 自定义协议跳转，dev 自测拿票据走这个参数。生产环境行为不变（恒 302）。
     */
    @GetMapping("/wecom/callback")
    public Object wecomCallback(@RequestParam("code") String code,
                              @RequestParam(value = "state", required = false) String state,
                              @RequestParam(value = "format", required = false) String format,
                              HttpServletRequest request,
                              HttpServletResponse response) throws IOException {
        String ip = ClientIp.of(request);
        boolean asJson = "json".equalsIgnoreCase(format) && authProps.isDevLoginEnabled();
        try {
            String ticket = authService.handleWeComCallback(code);
            if (asJson) {
                return ApiResponse.ok(Map.of("ticket", ticket));
            }
            response.sendRedirect(buildRedirect(ticket, state, null));
        } catch (BizException e) {
            log.warn("企微回调失败：{}", e.getMessage());
            auditService.loginFail(null, "企微回调失败：" + e.getMessage(), ip, null);
            if (asJson) {
                throw e;
            }
            response.sendRedirect(buildRedirect(null, state, e.getMessage()));
        }
        return null;
    }

    /** 票据换令牌 */
    @PostMapping("/exchange")
    public ApiResponse<TokenResponse> exchange(@Valid @RequestBody ExchangeRequest request,
                                                HttpServletRequest httpRequest) {
        return ApiResponse.ok(authService.exchange(request, ClientIp.of(httpRequest)));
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

    /**
     * 本地开发模拟登录（生产环境返回「接口不存在」）。
     *
     * <p>走的是与企微回调<b>完全相同</b>的路径（查身份 → 建档 → 票据 → 换发），
     * 因此本地能真实跑到「首次登录自动建档」等逻辑，而不是被 mock 掉。
     */
    @PostMapping("/dev-login")
    public ApiResponse<TokenResponse> devLogin(@Valid @RequestBody DevLoginRequest request,
                                                HttpServletRequest httpRequest) {
        if (!authProps.isDevLoginEnabled()) {
            throw new BizException(ErrorCode.NOT_FOUND, "接口不存在");
        }
        String ticket = authService.handleWeComCallback(request.userId());
        return ApiResponse.ok(authService.exchange(
                new ExchangeRequest(ticket, request.clientVersion()), ClientIp.of(httpRequest)));
    }

    /** 拼客户端回跳地址 */
    private String buildRedirect(String ticket, String state, String error) {
        String template = weComProps.getClientRedirectTemplate();
        StringBuilder sb = new StringBuilder();
        if (error != null) {
            sb.append(template.contains("?") ? "&" : "?")
                    .append("error=").append(URLEncoder.encode(error, StandardCharsets.UTF_8));
        } else {
            sb.append(template.replace("{ticket}",
                    URLEncoder.encode(ticket == null ? "" : ticket, StandardCharsets.UTF_8)));
        }
        if (state != null && !state.isBlank()) {
            sb.append(template.contains("?") ? "&" : "?")
                    .append("state=").append(URLEncoder.encode(state, StandardCharsets.UTF_8));
        }
        return sb.toString();
    }
}
