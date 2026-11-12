package cn.infocenter.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT 配置（{@code infocenter.jwt.*}）。
 */
@Data
@ConfigurationProperties(prefix = "infocenter.jwt")
public class JwtProperties {

    /**
     * 签名密钥（HS256）。<b>必须由环境变量注入，长度 ≥ 32 字节</b>；
     * 缺失或过短时应用启动即失败（fail-fast），不允许用默认值兜底。
     */
    private String secret;

    /** 签发者 */
    private String issuer = "infocenter-server";

    /**
     * 访问令牌有效期（秒）。默认 1800（30 分钟）——
     * 客户端运行期间每 30 分钟静默续期一次，用户无感。
     */
    private long accessTokenTtlSeconds = 1800L;

    /**
     * 刷新令牌有效期（秒）。默认 7 天。
     *
     * <p>刷新令牌是<b>无状态</b>的，服务端不落库（Phase 1 无会话表，D15 瘦身）。
     * 「App 关闭即销毁内存凭证」由客户端保证：进程退出即失去内存里的令牌，
     * 服务端无法也无权主动吊销 —— 需要强制吊销时走「禁用账号」通道，
     * 该通道在每次请求时校验 {@code sys_user.status}，<b>即时生效</b>。
     */
    private long refreshTokenTtlSeconds = 604800L;

    /** 令牌请求头名 */
    private String header = "Authorization";

    /** 令牌前缀（含尾部空格） */
    private String prefix = "Bearer ";
}
