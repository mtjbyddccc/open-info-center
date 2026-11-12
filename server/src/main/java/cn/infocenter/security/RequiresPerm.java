package cn.infocenter.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 功能权限点校验（<b>L-A 维度</b>：角色 → 能用哪些功能）。
 *
 * <p>与「人 × 库 × 表」授权（{@code sys_user_ds_grant}，L-B 维度）<b>正交</b>：
 * 有 {@code wb} 权限点不代表能查某个库，查某库还要过 L-B 那一关。
 *
 * <p>用法：
 * <pre>{@code
 * // 需要其中任意一个权限点
 * @RequiresPerm({"approve", "admin"})
 * @PostMapping("/approve")
 * public ApiResponse<Void> approve(...) { ... }
 *
 * // 需要同时具备
 * @RequiresPerm(value = {"audit", "ds"}, requireAll = true)
 * }</pre>
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequiresPerm {

    /** 需要的权限点短码（见 {@link ClientPerms}） */
    String[] value();

    /**
     * 是否要求<b>同时</b>具备全部权限点。
     *
     * @default false 默认「任一满足即可」
     */
    boolean requireAll() default false;
}
