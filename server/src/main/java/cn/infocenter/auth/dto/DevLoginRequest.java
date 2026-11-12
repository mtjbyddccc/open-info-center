package cn.infocenter.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 本地开发模拟登录请求（生产环境该接口不存在）。
 *
 * @param userId        企微 UserID（如 {@code demo_zhangsan}）
 * @param clientVersion 客户端版本
 */
public record DevLoginRequest(
        @NotBlank(message = "缺少演示身份") String userId,
        @NotBlank(message = "缺少客户端版本") String clientVersion) {
}
