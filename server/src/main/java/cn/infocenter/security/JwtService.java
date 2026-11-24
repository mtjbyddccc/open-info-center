package cn.infocenter.security;

import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SignatureException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * JWT 签发与校验（HS256）。
 *
 * <p><b>无状态设计</b>（Phase 1 无会话表，D15 瘦身）：
 * <ul>
 *   <li>服务端不落库任何会话记录，令牌自签自验；</li>
 *   <li>「App 关闭即销毁内存凭证」由客户端保证（进程退出即丢失令牌）；</li>
 *   <li>需要强制失效时走「禁用账号」通道 —— {@link JwtAuthFilter} 每次请求都校验
 *       {@code sys_user.status}，禁用<b>即时生效</b>，不依赖令牌自然过期。</li>
 * </ul>
 *
 * <p>密钥管理：签名密钥只从环境变量注入，缺失或短于 32 字节时<b>启动即失败</b>，
 * 不允许用默认值兜底（fail-fast）。
 */
@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    /** 令牌类型：访问令牌 */
    private static final String TYPE_ACCESS = "access";
    /** 令牌类型：刷新令牌 */
    private static final String TYPE_REFRESH = "refresh";

    private static final String CLAIM_TYPE = "typ";
    private static final String CLAIM_UID = "uid";
    private static final String CLAIM_NAME = "name";
    private static final String CLAIM_DEPT = "dept";
    private static final String CLAIM_ROLES = "roles";
    private static final String CLAIM_PERMS = "perms";
    private static final String CLAIM_CV = "cv";

    private final JwtProperties props;
    private final SecretKey key;

    public JwtService(JwtProperties props) {
        this.props = props;
        this.key = buildKey(props.getSecret());
    }

    private static SecretKey buildKey(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT 签名密钥未配置：请通过环境变量 INFOCENTER_JWT_SECRET 注入（长度 ≥ 32 字节）");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException(
                    "JWT 签名密钥长度不足 32 字节（当前 " + bytes.length + " 字节），HS256 要求至少 32 字节");
        }
        return Keys.hmacShaKeyFor(bytes);
    }

    // ------------------------------------------------------------------
    // 签发
    // ------------------------------------------------------------------

    /**
     * 签发访问令牌（含身份 + 角色 + 权限点，客户端无需再调 {@code /me} 就能渲染菜单）。
     */
    public String issueAccessToken(LoginUser user) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(props.getAccessTokenTtlSeconds());
        return Jwts.builder()
                .setIssuer(props.getIssuer())
                .setSubject(String.valueOf(user.userId()))
                .claim(CLAIM_TYPE, TYPE_ACCESS)
                .claim(CLAIM_UID, user.userId())
                .claim(CLAIM_NAME, user.name())
                .claim(CLAIM_DEPT, user.deptName())
                .claim(CLAIM_ROLES, user.roles())
                .claim(CLAIM_PERMS, user.perms())
                .claim(CLAIM_CV, user.clientVersion())
                .setIssuedAt(Date.from(now))
                .setExpiration(Date.from(exp))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    /**
     * 签发刷新令牌。只带身份，不带权限点 —— 续期时重新从库里取角色与权限，
     * 保证「角色被回收后旧令牌续不出新权限」。
     */
    public String issueRefreshToken(Long userId) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(props.getRefreshTokenTtlSeconds());
        return Jwts.builder()
                .setIssuer(props.getIssuer())
                .setSubject(String.valueOf(userId))
                .claim(CLAIM_TYPE, TYPE_REFRESH)
                .claim(CLAIM_UID, userId)
                .setIssuedAt(Date.from(now))
                .setExpiration(Date.from(exp))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    // ------------------------------------------------------------------
    // 校验
    // ------------------------------------------------------------------

    /**
     * 校验访问令牌并还原登录用户。
     *
     * @throws BizException 令牌缺失 / 非法 / 过期时抛 {@link ErrorCode#TOKEN_INVALID}
     */
    public LoginUser parseAccessToken(String token) {
        Claims claims = parse(token);
        if (!TYPE_ACCESS.equals(claims.get(CLAIM_TYPE, String.class))) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "令牌类型不正确，请重新登录");
        }
        Long userId = readUid(claims);
        List<String> roles = readList(claims, CLAIM_ROLES);
        List<String> perms = readList(claims, CLAIM_PERMS);
        return new LoginUser(
                userId,
                null,
                claims.get(CLAIM_NAME, String.class),
                claims.get(CLAIM_DEPT, String.class),
                null,
                roles,
                perms,
                claims.get(CLAIM_CV, String.class));
    }

    /**
     * 校验刷新令牌并取出用户 ID。
     *
     * @throws BizException 令牌非法 / 过期时抛 {@link ErrorCode#REFRESH_TOKEN_INVALID}
     */
    public Long parseRefreshToken(String token) {
        Claims claims;
        try {
            claims = parse(token);
        } catch (BizException e) {
            throw new BizException(ErrorCode.REFRESH_TOKEN_INVALID, e.getMessage());
        }
        if (!TYPE_REFRESH.equals(claims.get(CLAIM_TYPE, String.class))) {
            throw new BizException(ErrorCode.REFRESH_TOKEN_INVALID, "不是有效的刷新令牌，请重新扫码登录");
        }
        return readUid(claims);
    }

    private Claims parse(String token) {
        if (token == null || token.isBlank()) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "访问令牌为空");
        }
        try {
            return Jwts.parserBuilder()
                    .setSigningKey(key)
                    .requireIssuer(props.getIssuer())
                    .build()
                    .parseClaimsJws(token)
                    .getBody();
        } catch (ExpiredJwtException e) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "登录状态已过期，请重新登录");
        } catch (SignatureException e) {
            log.warn("JWT 签名校验失败：{}", e.getMessage());
            throw new BizException(ErrorCode.TOKEN_INVALID, "访问令牌无效，请重新登录");
        } catch (MalformedJwtException e) {
            log.warn("JWT 格式非法：{}", e.getMessage());
            throw new BizException(ErrorCode.TOKEN_INVALID, "访问令牌格式不正确，请重新登录");
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("JWT 解析失败：{}", e.getMessage());
            throw new BizException(ErrorCode.TOKEN_INVALID, "访问令牌无效，请重新登录");
        }
    }

    private static Long readUid(Claims claims) {
        Object uid = claims.get(CLAIM_UID);
        if (uid instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(uid));
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "访问令牌缺少用户标识，请重新登录");
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> readList(Claims claims, String name) {
        Object v = claims.get(name);
        if (v instanceof List<?> list) {
            return (List<String>) list;
        }
        return List.of();
    }
}
