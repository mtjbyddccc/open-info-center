package cn.infocenter.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 企微应用配置（{@code infocenter.auth.wecom.*}）。
 *
 * <p>凭据一律走环境变量，不落配置文件、不进仓库。
 */
@Data
@ConfigurationProperties(prefix = "infocenter.auth.wecom")
public class WeComProperties {

    /** 企业 ID */
    private String corpId;

    /** 应用 AgentId */
    private String agentId;

    /** 应用 Secret */
    private String secret;

    /**
     * 企微 OAuth 回调地址（服务端）。企微扫码授权后回跳到这里，
     * 服务端换取 userid 后生成一次性 loginTicket，再 302 到客户端自定义协议。
     */
    private String callbackUrl;

    /** 企微接口访问令牌地址 */
    private String tokenUrl = "https://qyapi.weixin.qq.com/cgi-bin/gettoken";

    /** 企微用户信息接口地址 */
    private String userInfoUrl = "https://qyapi.weixin.qq.com/cgi-bin/user/get";

    /**
     * 客户端自定义协议回调模板（重定向目标）。
     * 占位符 {@code {ticket}} 会被一次性票据替换。
     */
    private String clientRedirectTemplate = "infocenter://login?ticket={ticket}";

    /** 配置是否完整（决定走真实企微还是本地模拟） */
    public boolean isConfigured() {
        return corpId != null && !corpId.isBlank()
                && agentId != null && !agentId.isBlank()
                && secret != null && !secret.isBlank();
    }
}
