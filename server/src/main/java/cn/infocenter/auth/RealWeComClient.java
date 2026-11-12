package cn.infocenter.auth;

import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.WeComProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

/**
 * 真实企微客户端。
 *
 * <p>流程（企微网页授权，scope=snsapi_base）：
 * <ol>
 *   <li>客户端拉起授权页 → 用户扫码 → 企微 302 回 {@code /api/v1/auth/wecom/callback?code=xxx}；</li>
 *   <li>用 {@code code} + 企业 access_token 调 {@code /cgi-bin/auth/getuserinfo} 换 {@code userid}；</li>
 *   <li>用 {@code userid} 调 {@code /cgi-bin/user/get} 取姓名 / 部门 / 邮箱 / 手机。</li>
 * </ol>
 *
 * <p>企微应用凭据只从环境变量注入，不落配置文件。
 */
@Component
@ConditionalOnProperty(name = "infocenter.auth.dev-login-enabled", havingValue = "false",
        matchIfMissing = true)
public class RealWeComClient implements WeComClient {

    private static final Logger log = LoggerFactory.getLogger(RealWeComClient.class);

    private final WeComProperties props;
    private final RestTemplate restTemplate;

    public RealWeComClient(WeComProperties props, RestTemplate restTemplate) {
        this.props = props;
        this.restTemplate = restTemplate;
    }

    @Override
    public boolean isConfigured() {
        return props.isConfigured();
    }

    @Override
    public WeComUserInfo fetchUserByCode(String code) {
        if (!props.isConfigured()) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "企微应用未配置：请注入 WECOM_CORP_ID / WECOM_AGENT_ID / WECOM_SECRET");
        }
        String accessToken = fetchAccessToken();
        String wecomUserid = fetchUseridByCode(accessToken, code);
        WeComUserInfo info = fetchUserProfile(accessToken, wecomUserid);
        log.info("企微鉴权成功：wecomUserid={}", wecomUserid);
        return info;
    }

    /** 取企业 access_token（企微侧有缓存，这里每次都取，简单可靠；Phase 2 可加本地缓存） */
    @SuppressWarnings("unchecked")
    private String fetchAccessToken() {
        String url = props.getTokenUrl() + "?corpid=" + props.getCorpId()
                + "&corpsecret=" + props.getSecret()
                + "&agentid=" + props.getAgentId();
        Map<String, Object> body;
        try {
            body = restTemplate.getForObject(url, Map.class);
        } catch (RestClientException e) {
            log.error("获取企微 access_token 失败：{}", e.getMessage());
            throw new BizException(ErrorCode.RULE_VIOLATION, "企微鉴权服务不可用，请稍后重试");
        }
        Integer errcode = (Integer) body.get("errcode");
        if (errcode != null && errcode != 0) {
            log.warn("企微 access_token 获取失败：errcode={} errmsg={}", errcode, body.get("errmsg"));
            throw new BizException(ErrorCode.RULE_VIOLATION, "企微鉴权失败，请重新扫码");
        }
        String token = (String) body.get("access_token");
        if (token == null || token.isBlank()) {
            throw new BizException(ErrorCode.RULE_VIOLATION, "企微未返回 access_token，请重新扫码");
        }
        return token;
    }

    /** 用授权码换 userid */
    @SuppressWarnings("unchecked")
    private String fetchUseridByCode(String accessToken, String code) {
        String url = "https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo"
                + "?access_token=" + accessToken + "&code=" + code;
        Map<String, Object> body;
        try {
            body = restTemplate.getForObject(url, Map.class);
        } catch (RestClientException e) {
            log.error("企微 userinfo 换取失败：{}", e.getMessage());
            throw new BizException(ErrorCode.RULE_VIOLATION, "企微鉴权失败，请重新扫码");
        }
        Integer errcode = (Integer) body.get("errcode");
        if (errcode != null && errcode != 0) {
            log.warn("企微 userinfo 换取失败：errcode={} errmsg={}", errcode, body.get("errmsg"));
            throw new BizException(ErrorCode.RULE_VIOLATION, "企微鉴权失败，请重新扫码");
        }
        String userid = (String) body.get("userid");
        if (userid == null || userid.isBlank()) {
            throw new BizException(ErrorCode.RULE_VIOLATION, "企微未返回用户标识，请重新扫码");
        }
        return userid;
    }

    /** 取用户资料（姓名 / 部门 / 邮箱 / 手机） */
    @SuppressWarnings("unchecked")
    private WeComUserInfo fetchUserProfile(String accessToken, String wecomUserid) {
        String url = props.getUserInfoUrl() + "?access_token=" + accessToken + "&userid=" + wecomUserid;
        Map<String, Object> body;
        try {
            body = restTemplate.getForObject(url, Map.class);
        } catch (RestClientException e) {
            log.error("企微用户资料获取失败：{}", e.getMessage());
            // 资料拿不到不阻断登录 —— 用 userid 兜底建档，后续同步时补齐
            return new WeComUserInfo(wecomUserid, wecomUserid, null, null, null, null, null);
        }
        Integer errcode = (Integer) body.get("errcode");
        if (errcode != null && errcode != 0) {
            log.warn("企微用户资料获取失败：errcode={} errmsg={}", errcode, body.get("errmsg"));
            return new WeComUserInfo(wecomUserid, wecomUserid, null, null, null, null, null);
        }
        Map<String, Object> dept = (Map<String, Object>) body.get("department");
        return new WeComUserInfo(
                wecomUserid,
                (String) body.get("name"),
                dept == null || dept.get("id") == null ? null : String.valueOf(dept.get("id")),
                dept == null ? null : (String) dept.get("name"),
                (String) body.get("email"),
                (String) body.get("mobile"),
                (String) body.get("avatar"));
    }
}
