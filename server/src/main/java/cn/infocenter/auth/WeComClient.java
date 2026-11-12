package cn.infocenter.auth;

/**
 * 企微用户信息获取接口。
 *
 * <p>两个实现：
 * <ul>
 *   <li>{@link RealWeComClient} —— 真实环境，走企微 OAuth + 通讯录接口；</li>
 *   <li>{@link DevWeComClient} —— 本地开发模拟，直接把 code 当作 wecomUserid。</li>
 * </ul>
 */
public interface WeComClient {

    /**
     * 用企微授权回调的 {@code code} 换取用户资料。
     *
     * @param code 企微 OAuth 授权码
     * @return 企微用户资料
     * @throws cn.infocenter.common.error.BizException 鉴权失败时抛出
     */
    WeComUserInfo fetchUserByCode(String code);

    /** 当前实现是否可用（配置是否完整） */
    boolean isConfigured();
}
