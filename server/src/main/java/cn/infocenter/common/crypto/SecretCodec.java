package cn.infocenter.common.crypto;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 数据源口令的存取编解码（V14 起<b>不再加密</b>）。
 *
 * <p><b>为什么去掉加密</b>：AES-GCM 的主密钥来自环境变量
 * {@code INFOCENTER_CREDENTIAL_KEY}，一旦该值变化，历史密文就再也解不开，
 * 表现为「读取表清单失败：只读账号凭证解密失败（密文或密钥不匹配）」——
 * 而 AES-GCM 不可逆，只能逐条重录密码，运维代价极高且反复发生。
 * 权衡后改为<b>可逆存储</b>：口令永远能读回，不会再出现解不开的情况。
 *
 * <p><b>安全影响（必须知情）</b>：口令在库中以 Base64 明文存放，
 * 能读 {@code ds_credential} 表的人即可读到明文口令。因此：
 * <ul>
 *   <li>数据库账号权限必须收紧到「只有应用账号能读该表」；</li>
 *   <li>备份文件、导出文件按敏感数据管理；</li>
 *   <li><b>不要</b>在日志、响应体、审计里输出 {@code secret_cipher} 内容。</li>
 * </ul>
 *
 * <p><b>兼容旧数据</b>：{@code secret_key_id='PLAIN'} 走本类的直接解码；
 * 历史行仍是 {@code 'v1'}（AES-GCM 密文），仍按旧逻辑解密 —— 能解就继续用，
 * 解不开时给出「请重新录入密码」的明确提示，而不是抛出无法理解的底层异常。
 */
public final class SecretCodec {

    /** 新写入行使用的 keyId（标记为「未加密」存储） */
    public static final String KEY_ID_PLAIN = "PLAIN";

    private SecretCodec() {
    }

    /** 编码结果：iv 置空（旧列保留但不使用），cipher = Base64(明文) */
    public record Encoded(byte[] iv, byte[] cipher) {
    }

    /** 明文口令 → 可逆存储的两个列值 */
    public static Encoded encode(String plain) {
        if (plain == null || plain.isEmpty()) {
            throw new IllegalArgumentException("口令不能为空");
        }
        byte[] cipher = Base64.getEncoder().encode(plain.getBytes(StandardCharsets.UTF_8));
        // iv 列是 NOT NULL（历史结构），给一个空数组占位；解析时按 keyId 忽略它
        return new Encoded(new byte[0], cipher);
    }

    /**
     * 从库里的列值还原明文口令。
     *
     * @param secretKeyId 写入时的密钥版本；{@code PLAIN} = 未加密
     * @param secretIv    AES 旧数据的 IV（PLAIN 行忽略）
     * @param secretCipher 密文 / Base64 明文
     * @param masterKey   当前主密钥（Base64），仅旧数据需要；可为空
     * @return 明文口令
     * @throws SecretUnavailableException 旧密文解不开（密钥已变），需重新录入
     */
    public static String decode(String secretKeyId, byte[] secretIv, byte[] secretCipher, String masterKey) {
        if (secretCipher == null || secretCipher.length == 0) {
            throw new SecretUnavailableException("该数据源凭证为空，请重新录入密码");
        }
        // ① 新格式：Base64 明文，永远可解
        if (KEY_ID_PLAIN.equalsIgnoreCase(secretKeyId)) {
            try {
                byte[] raw = Base64.getDecoder().decode(secretCipher);
                return new String(raw, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new SecretUnavailableException("凭证格式异常，请重新录入密码");
            }
        }
        // ② 历史格式：AES-GCM，用当前主密钥尝试解密
        if (masterKey == null || masterKey.isBlank()) {
            throw new SecretUnavailableException(
                    "该数据源凭证由旧版加密方式保存，且服务端未配置主密钥，无法读取；请重新录入密码");
        }
        if (secretIv == null || secretIv.length == 0) {
            throw new SecretUnavailableException("凭证数据不完整，请重新录入密码");
        }
        try {
            byte[] plain = AesGcm.decrypt(AesGcm.decodeKey(masterKey), secretIv, secretCipher);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (AesGcm.AesGcmException e) {
            // 关键改进：不再把「密文或密钥不匹配」这种底层报错甩给用户，
            // 直接告诉他可执行的下一步 —— 加解密已不可逆，只能重录。
            throw new SecretUnavailableException(
                    "该数据源凭证由旧版加密方式保存，且主密钥已变更无法解开；请联系管理员重新录入密码");
        }
    }

    /** 凭证不可用（需重新录入）—— 调用方据此给出明确提示，而不是 500 */
    public static class SecretUnavailableException extends RuntimeException {
        public SecretUnavailableException(String message) {
            super(message);
        }
    }
}
