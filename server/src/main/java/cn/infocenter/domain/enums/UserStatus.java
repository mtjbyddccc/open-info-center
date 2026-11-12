package cn.infocenter.domain.enums;

/**
 * 用户账号状态。
 *
 * <p>离职由企微同步置 {@link #LEFT}；禁用由管理员置 {@link #DISABLED}。
 * 两种状态都会让已签发的 JWT 在下一次请求时立即失效（不依赖令牌自然过期）。
 */
public enum UserStatus {

    /** 在职，正常 */
    ACTIVE("在职"),
    /** 被管理员禁用 */
    DISABLED("已禁用"),
    /** 已离职（企微同步） */
    LEFT("已离职");

    private final String desc;

    UserStatus(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /** 是否为可登录状态 */
    public boolean isLoginable() {
        return this == ACTIVE;
    }
}
