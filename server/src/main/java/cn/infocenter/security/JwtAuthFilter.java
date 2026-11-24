package cn.infocenter.security;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.InfocenterProperties;
import cn.infocenter.config.JwtProperties;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.enums.UserStatus;
import cn.infocenter.mapper.SysUserMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 认证过滤器 —— 解析 Bearer 令牌、校验账号状态、执行版本强控。
 *
 * <p>三道关卡：
 * <ol>
 *   <li><b>令牌有效</b>：签名、过期、类型正确；</li>
 *   <li><b>账号有效</b>：每次请求都查一次 {@code sys_user.status}
 *       —— 禁用 / 离职<b>即时生效</b>，不等令牌自然过期；</li>
 *   <li><b>版本达标</b>：客户端版本低于 {@code infocenter.min-client-version} 一律拒绝。</li>
 * </ol>
 *
 * <p>第 2 条会为每个已认证请求产生一次主键索引查询。这是「禁用即时生效」与
 * 「无状态 JWT」之间的必要代价 —— 若后续成为瓶颈，可加 10~15 秒的短 TTL 状态缓存
 * （并接受「禁用后最多延迟一个 TTL 生效」的取舍）。
 */
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthFilter.class);

    /** 免鉴权路径（登录相关 + 健康检查） */
    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/api/v1/ping",
            "/api/v1/auth/login",
            "/api/v1/auth/refresh",
            "/actuator/health",
            // OpenAPI 文档（springdoc）：默认禁用，仅在 local profile 放开；
            // 这里的放行只是让 JWT 过滤器不拦，真正的开关在 springdoc.api-docs.enabled
            "/v3/api-docs",
            "/v3/api-docs.yaml",
            "/v3/api-docs/swagger-config",
            "/swagger-ui.html",
            "/swagger-ui/index.html",
            "/swagger-ui/oauth2-redirect.html");

    /** 客户端版本请求头（令牌里的版本缺失时的兜底来源） */
    private static final String HEADER_CLIENT_VERSION = "X-Client-Version";

    private final JwtService jwtService;
    private final SysUserMapper sysUserMapper;
    private final JwtProperties jwtProps;
    private final InfocenterProperties infocenterProps;
    private final ObjectMapper objectMapper;

    public JwtAuthFilter(JwtService jwtService,
                         SysUserMapper sysUserMapper,
                         JwtProperties jwtProps,
                         InfocenterProperties infocenterProps,
                         ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.sysUserMapper = sysUserMapper;
        this.jwtProps = jwtProps;
        this.infocenterProps = infocenterProps;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (isPublic(path)) {
            chain.doFilter(request, response);
            return;
        }

        String token = extractToken(request);
        if (token == null) {
            writeError(response, ErrorCode.TOKEN_MISSING);
            return;
        }

        LoginUser tokenUser;
        try {
            tokenUser = jwtService.parseAccessToken(token);
        } catch (BizException e) {
            writeError(response, e.getErrorCode(), e.getMessage());
            return;
        }

        // 账号状态即时校验
        SysUser dbUser = sysUserMapper.selectById(tokenUser.userId());
        if (dbUser == null) {
            writeError(response, ErrorCode.USER_DISABLED, "账号不存在，请重新登录");
            return;
        }
        if (dbUser.getStatus() != UserStatus.ACTIVE) {
            writeError(response, ErrorCode.USER_DISABLED,
                    "账号状态为「" + dbUser.getStatus().getDesc() + "」，请联系管理员");
            return;
        }

        // 版本强控
        String version = tokenUser.clientVersion() != null
                ? tokenUser.clientVersion()
                : request.getHeader(HEADER_CLIENT_VERSION);
        if (ClientVersion.isLowerThan(version, infocenterProps.getMinClientVersion())) {
            writeError(response, ErrorCode.CLIENT_VERSION_TOO_LOW,
                    "客户端版本过低（当前 " + (version == null ? "未知" : version)
                            + "，最低要求 " + infocenterProps.getMinClientVersion() + "），请升级后再登录",
                    infocenterProps.versionPolicyData(version));
            return;
        }

        // 用库里的最新姓名 / 部门 / 中心覆盖令牌快照（改名换部门后立即生效）
        LoginUser user = new LoginUser(
                dbUser.getId(),
                dbUser.getWecomUserid(),
                dbUser.getName(),
                dbUser.getDeptName(),
                dbUser.getCenterName(),
                tokenUser.roles(),
                tokenUser.perms(),
                version);

        CurrentUserHolder.set(user);
        try {
            chain.doFilter(request, response);
        } finally {
            CurrentUserHolder.clear();
        }
    }

    /** 免鉴权路径判定 */
    private boolean isPublic(String path) {
        if (PUBLIC_PATHS.contains(path)) {
            return true;
        }
        // Swagger UI 静态资源（/swagger-ui/**）与 api-docs 子路径
        if (path.startsWith("/swagger-ui/") || path.startsWith("/v3/api-docs/")) {
            return true;
        }
        // 未来可能出现的公开静态资源
        return path.startsWith("/static/") || path.startsWith("/assets/");
    }

    /** 从请求头取 Bearer 令牌 */
    private String extractToken(HttpServletRequest request) {
        String header = request.getHeader(jwtProps.getHeader());
        if (header == null || header.isBlank()) {
            return null;
        }
        String prefix = jwtProps.getPrefix() == null ? "Bearer " : jwtProps.getPrefix();
        if (!header.startsWith(prefix)) {
            return null;
        }
        String token = header.substring(prefix.length()).trim();
        return token.isEmpty() ? null : token;
    }

    private void writeError(HttpServletResponse response, ErrorCode code) throws IOException {
        writeError(response, code, code.getMsg());
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String msg) throws IOException {
        writeError(response, code, msg, null);
    }

    /**
     * 写错误响应，可携带结构化补充数据。
     *
     * <p>版本强控（{@code 40304}）需要把「最低版本 / 下载地址」一并告诉客户端，
     * 否则客户端只能把一句提示文案丢给用户，用户既不知道升到哪版也无处下载。
     */
    private void writeError(HttpServletResponse response, ErrorCode code, String msg, Object data)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(code.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        ApiResponse<Object> body = data == null
                ? ApiResponse.fail(code, msg)
                : ApiResponse.fail(code, msg, data);
        response.getWriter().write(objectMapper.writeValueAsString(body));
        response.getWriter().flush();
    }
}
