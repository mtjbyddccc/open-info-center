package cn.infocenter.auth;

import cn.infocenter.config.AuthProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 密码登录失败计数（防暴力破解）。
 *
 * <p>策略：同一账号连续失败 {@code infocenter.auth.max-login-attempts}（默认 5）次后，
 * 锁定 {@code infocenter.auth.lock-minutes}（默认 5）分钟。锁定期间即使密码正确也拒绝。
 *
 * <p><b>实现边界（务必知悉）</b>：
 * <ul>
 *   <li>计数在<b>内存</b>里，重启即清零；多实例部署时各实例独立计数，
 *       攻击者可通过分散请求绕过 —— 真上生产建议换 Redis 计数；</li>
 *   <li>按「账号」维度计数，不做 IP 维度限流（IP 维度应由网关 / Nginx 承担）。</li>
 * </ul>
 *
 * <p>刻意不锁「不存在的账号」以外的任何信息：{@link #isLocked} 对未知账号恒 false，
 * 避免把「这个账号存在且被锁了」当成账号枚举的旁路。
 */
@Component
public class LoginAttemptService {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);

    /** 计数表超过该规模时触发一次过期清理，防止被随机用户名撑爆内存 */
    private static final int SWEEP_THRESHOLD = 10_000;

    private final AuthProperties props;

    /** key = username 小写归一，value = 失败计数与锁定截止时间 */
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public LoginAttemptService(AuthProperties props) {
        this.props = props;
    }

    /**
     * 账号当前是否处于锁定期。
     *
     * @param username 登录名
     */
    public boolean isLocked(String username) {
        Bucket bucket = buckets.get(normalize(username));
        if (bucket == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (bucket.lockedUntil > now) {
            return true;
        }
        if (bucket.lockedUntil > 0) {
            // 锁定已到期 → 清零重新计数
            buckets.remove(normalize(username));
        }
        return false;
    }

    /**
     * 剩余锁定时间（秒）；未锁定返回 0。
     */
    public long remainingLockSeconds(String username) {
        Bucket bucket = buckets.get(normalize(username));
        if (bucket == null || bucket.lockedUntil <= 0) {
            return 0L;
        }
        long remainMs = bucket.lockedUntil - System.currentTimeMillis();
        return remainMs <= 0 ? 0L : (remainMs + 999) / 1000;
    }

    /**
     * 记一次失败。达到阈值时进入锁定期。
     */
    public void onFailure(String username) {
        sweepIfNeeded();
        Bucket bucket = buckets.computeIfAbsent(normalize(username), k -> new Bucket());
        synchronized (bucket) {
            bucket.failures++;
            if (bucket.failures >= props.getMaxLoginAttempts()) {
                bucket.lockedUntil = System.currentTimeMillis() + props.getLockMinutes() * 60_000L;
                log.warn("账号 {} 连续登录失败 {} 次，锁定 {} 分钟",
                        username, bucket.failures, props.getLockMinutes());
            }
        }
    }

    /** 登录成功：清零该账号的失败计数 */
    public void onSuccess(String username) {
        buckets.remove(normalize(username));
    }

    /** 当前失败次数（未锁定也返回计数，便于日志排查） */
    public int failureCount(String username) {
        Bucket bucket = buckets.get(normalize(username));
        return bucket == null ? 0 : bucket.failures;
    }

    private String normalize(String username) {
        return username == null ? "" : username.trim().toLowerCase();
    }

    /** 规模过大时清掉所有已过期的桶（含已解锁与无锁定的纯计数桶） */
    private void sweepIfNeeded() {
        if (buckets.size() < SWEEP_THRESHOLD) {
            return;
        }
        long now = System.currentTimeMillis();
        buckets.entrySet().removeIf(e -> e.getValue().lockedUntil == 0 || e.getValue().lockedUntil <= now);
    }

    /** 单个账号的失败计数与锁定截止时间 */
    private static final class Bucket {
        /** 连续失败次数 */
        private int failures;
        /** 锁定截止时间戳（ms）；0 表示未锁定 */
        private long lockedUntil;
    }
}
