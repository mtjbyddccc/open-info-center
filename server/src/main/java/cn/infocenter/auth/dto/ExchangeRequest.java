package cn.infocenter.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 票据换令牌请求。
 *
 * @param ticket        企微回调下发的一次性票据
 * @param clientVersion 客户端版本（用于版本强控）
 */
public record ExchangeRequest(
        @NotBlank(message = "缺少登录票据") String ticket,
        @NotBlank(message = "缺少客户端版本") String clientVersion) {
}
