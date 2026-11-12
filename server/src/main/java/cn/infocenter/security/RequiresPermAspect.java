package cn.infocenter.security;

import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * {@link RequiresPerm} 切面 —— 服务端逐接口的功能权限点校验。
 *
 * <p>本项目<b>不使用 Spring Security</b>：只需要「Bearer 令牌 + 方法级权限点」两件事，
 * 引入 Security 会带来 session / CSRF / form-login 的一整套默认行为，
 * 与 Electron 客户端的无状态 Bearer 模型冲突。改用 MVC 过滤器 + AOP 切面，
 * 攻击面更小，行为更可预测。
 *
 * <p>权限点取自令牌里的 {@code perms} 声明。声明在<b>登录时</b>由服务端根据用户持有的角色计算，
 * 续期时重新计算 —— 角色被回收后，旧的访问令牌在到期前可能仍有旧权限，
 * 因此角色变更需要配合「禁用账号」或「缩短 access token TTL」来即时收权。
 */
@Aspect
@Component
@Order(10)
public class RequiresPermAspect {

    /** 方法级标注 */
    @Around("@annotation(requiresPerm)")
    public Object checkMethod(ProceedingJoinPoint pjp, RequiresPerm requiresPerm) throws Throwable {
        verify(requiresPerm);
        return pjp.proceed();
    }

    /** 类级标注（整个 Controller 都要求某些权限点） */
    @Around("@within(requiresPerm)")
    public Object checkType(ProceedingJoinPoint pjp, RequiresPerm requiresPerm) throws Throwable {
        verify(requiresPerm);
        return pjp.proceed();
    }

    private void verify(RequiresPerm requiresPerm) {
        LoginUser user = CurrentUserHolder.require();
        List<String> need = Arrays.asList(requiresPerm.value());
        boolean pass = requiresPerm.requireAll()
                ? need.stream().allMatch(user::hasPerm)
                : need.stream().anyMatch(user::hasPerm);
        if (!pass) {
            String desc = need.stream().map(ClientPerms::describe).collect(Collectors.joining(" / "));
            throw new BizException(ErrorCode.PERM_DENIED, "没有该操作的权限（需要：" + desc + "）");
        }
    }
}
