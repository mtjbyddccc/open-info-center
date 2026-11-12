package cn.infocenter.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 口令校验器 —— BCrypt 比对，不接受任何明文存储形态。
 *
 * <p>与参考项目 <b>kpi-360</b> 口径一致：共享表 {@code sys_user.password} 里存的就是
 * BCrypt 密文（{@code $2a$10$...}，60 字符），登录直接 {@code checkpw} 比对即可。
 * 初始口令 {@code 123456} 在库里也是密文，例如
 * {@code $2a$10$N.zmdr9k7uOCQb376NoUnuTJ8iAt6Z5EHsM8lE9lBOsl7iKTVKIUi}。
 *
 * <p>BCrypt 的 cost 写在哈希串里（{@code $2a$10$...}），校验时以串内值为准，
 * 因此将来提高 cost 只需对新口令用新 strength 编码，老哈希仍可校验通过。
 *
 * <p>本系统 Phase 1 <b>不提供改密接口</b>，因此这里不暴露 {@code encode}；
 * 改密仍由源系统（kpi-360）用 {@code BCrypt.hashpw(raw, BCrypt.gensalt())} 写入。
 */
@Component
public class PasswordVerifier {

    private static final Logger log = LoggerFactory.getLogger(PasswordVerifier.class);

    /** BCrypt 三种前缀（Spring Security 均支持校验） */
    private static final String[] BCRYPT_PREFIXES = { "$2a$", "$2b$", "$2y$" };

    /** 与源系统一致的 cost（仅用于耗时陪跑哈希，不参与编码） */
    private static final int STRENGTH = 10;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(STRENGTH);

    /**
     * 值是否为 BCrypt 形态。
     */
    public static boolean isBcrypt(String value) {
        if (value == null) {
            return false;
        }
        for (String prefix : BCRYPT_PREFIXES) {
            if (value.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验明文口令与 BCrypt 哈希是否匹配。
     *
     * @param raw    用户输入的口令
     * @param stored 本系统凭据表里的 BCrypt 哈希
     * @return 匹配返回 true；哈希缺失或格式非法一律 false（不抛异常，避免泄露内部状态）
     */
    public boolean matches(String raw, String stored) {
        if (raw == null || raw.isEmpty() || !isBcrypt(stored)) {
            return false;
        }
        try {
            return encoder.matches(raw, stored);
        } catch (IllegalArgumentException e) {
            log.warn("凭据哈希格式非法，按不匹配处理（哈希前缀={}）",
                    stored.length() >= 4 ? stored.substring(0, 4) : "?");
            return false;
        }
    }

    /**
     * 账号不存在时的「陪跑」校验，用于抹平时序差异（防账号枚举）。
     *
     * <p>用固定 BCrypt 哈希跑一次完整校验，使「用户不存在」与「口令错」耗时接近。
     */
    public void burnTime(String rawPassword) {
        encoder.matches(rawPassword == null ? "" : rawPassword, DUMMY_HASH);
    }

    /** 格式合法但内容无意义的 BCrypt 哈希（仅用于耗时陪跑，不对应任何账号） */
    private static final String DUMMY_HASH =
            "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";
}
