package cn.infocenter.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 静默续期请求。
 *
 * @param refreshToken  刷新令牌
 * @param clientVersion 客户端版本（用于版本强控）
 */
public record RefreshRequest(
        @NotBlank(message = "缺少刷新令牌") String refreshToken,
        @NotBlank(message = "缺少客户端版本") String clientVersion) {
}
