package cn.infocenter.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 认证域配置（{@code infocenter.auth.*}）。
 */
@Data
@ConfigurationProperties(prefix = "infocenter.auth")
public class AuthProperties {

    /**
     * 一次性 loginTicket 有效期（秒）。默认 60 秒 —— 票据只在
     * 「企微回调 → 客户端拉起」的瞬间使用，超时即作废。
     */
    private long loginTicketTtlSeconds = 60L;

    /**
     * 本地开发模拟登录开关。
     *
     * <p><b>生产环境必须为 false</b>。打开后可用 {@code /api/v1/auth/dev-login} 直接以指定身份换发令牌，
     * 完全绕过企微鉴权 —— 仅用于本地跑通闭环。
     */
    private boolean devLoginEnabled = false;

    /**
     * 首次登录自动建档开关（默认关闭）。
     *
     * <p>合规口径：登录人员由管理员在管理台预先建档，建档后才允许登录；
     * 未建档用户登录直接拒绝（「账号尚未开通」），避免企微通讯录里
     * 任何人扫码都产生零权限垃圾账号。
     *
     * <p>开启时保留旧的「首次登录自动建档」行为（同步姓名 / 部门），
     * 仅建议在内部可信环境下临时使用。
     */
    private boolean autoCreateUser = false;
}
