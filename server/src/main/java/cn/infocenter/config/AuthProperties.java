package cn.infocenter.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 认证域配置（{@code infocenter.auth.*}）。
 *
 * <p>登录只支持账号密码（{@code sys_user.password}，BCrypt），
 * 原企微扫码 / 一次性票据 / dev-login 相关配置已于 2026-11-12 移除。
 */
@Data
@ConfigurationProperties(prefix = "infocenter.auth")
public class AuthProperties {

    /**
     * 同一账号连续登录失败多少次后临时锁定（密码登录防暴力破解）。
     *
     * <p>计数在内存里（{@code LoginAttemptService}），<b>单实例有效</b>；
     * 多实例部署需换成 Redis / 数据库计数。
     */
    private int maxLoginAttempts = 5;

    /** 锁定时长（分钟） */
    private long lockMinutes = 5L;
}
