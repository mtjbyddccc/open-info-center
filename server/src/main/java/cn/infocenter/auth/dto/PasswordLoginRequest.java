package cn.infocenter.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 账号密码登录请求。
 *
 * <p>口令沿用旧系统共享表 {@code sys_user.password}（BCrypt，{@code $2a$} 前缀），
 * 本项目<b>只校验、不存储、不修改</b> —— 改密码仍走源系统。
 *
 * <p>⚠️ {@code password} 是敏感字段：任何日志、审计、异常消息都不得输出其原值。
 *
 * @param username      登录名（{@code sys_user.username}，唯一）
 * @param password      明文口令（仅用于本次 BCrypt 比对，不落库、不写日志）
 * @param clientVersion 客户端版本（用于版本强控）
 */
public record PasswordLoginRequest(
        @NotBlank(message = "请输入用户名") String username,
        @NotBlank(message = "请输入密码") String password,
        @NotBlank(message = "缺少客户端版本") String clientVersion) {

    /** 避免口令进入日志：toString 只留用户名与口令长度 */
    @Override
    public String toString() {
        return "PasswordLoginRequest[username=" + username
                + ", password=***(" + (password == null ? 0 : password.length()) + ")"
                + ", clientVersion=" + clientVersion + "]";
    }
}
