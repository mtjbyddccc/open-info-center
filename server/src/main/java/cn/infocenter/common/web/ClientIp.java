package cn.infocenter.common.web;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 客户端 IP 提取。
 *
 * <p>优先取反向代理写入的 {@code X-Forwarded-For} 首个地址；
 * 直连场景退回 {@code X-Real-IP}，最后退回 socket 远端地址。
 */
public final class ClientIp {

    private ClientIp() {
    }

    public static String of(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            String ip = comma > 0 ? xff.substring(0, comma) : xff;
            return ip.trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String remote = request.getRemoteAddr();
        return remote == null ? "" : remote;
    }
}
