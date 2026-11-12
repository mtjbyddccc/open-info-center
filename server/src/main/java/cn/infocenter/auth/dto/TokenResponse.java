package cn.infocenter.auth.dto;

/**
 * 令牌响应。
 *
 * <p><b>客户端必须把 {@code accessToken} / {@code refreshToken} 只放在内存里</b>，
 * 不写 localStorage、不写磁盘 —— 「App 关闭即销毁内存凭证」是本方案的核心安全假设。
 *
 * @param accessToken  访问令牌
 * @param refreshToken 刷新令牌（用于静默续期）
 * @param tokenType    令牌类型，固定 {@code Bearer}
 * @param expiresIn    访问令牌有效期（秒）
 * @param user         用户档案
 */
public record TokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        UserProfile user) {
}
