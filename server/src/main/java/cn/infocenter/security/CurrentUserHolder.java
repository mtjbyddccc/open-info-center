package cn.infocenter.security;

import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;

/**
 * 当前请求的登录用户上下文。
 *
 * <p>由 {@link JwtAuthFilter} 在请求进入时写入、请求结束时清理。
 * 异步任务（{@code @Async} / 线程池）中<b>不可</b>直接读取 —— 必须显式传递 {@link LoginUser}。
 */
public final class CurrentUserHolder {

    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    private CurrentUserHolder() {
    }

    public static void set(LoginUser user) {
        HOLDER.set(user);
    }

    /** 取当前登录用户，未登录返回 null */
    public static LoginUser get() {
        return HOLDER.get();
    }

    /** 取当前登录用户，未登录抛 401 */
    public static LoginUser require() {
        LoginUser user = HOLDER.get();
        if (user == null) {
            throw new BizException(ErrorCode.TOKEN_MISSING);
        }
        return user;
    }

    public static void clear() {
        HOLDER.remove();
    }
}
