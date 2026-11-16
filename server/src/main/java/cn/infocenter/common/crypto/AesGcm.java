package cn.infocenter.common.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * AES-256-GCM 加解密工具（数据源凭证专用）。
 *
 * <p>对应 {@code ds_credential} 的三列：{@code secret_cipher}（密文 + GCM tag）、
 * {@code secret_iv}（12 字节随机 IV）、主密钥来自 {@code infocenter.credential.key}（Base64）。
 *
 * <p><b>安全约定</b>：
 * <ul>
 *   <li>GCM IV 必须<b>每次加密随机生成</b>（12 字节），绝不复用 —— 同密钥同 IV 重放会彻底破坏 GCM 安全性；</li>
 *   <li>认证标签 128 位；解密失败（密文被篡改 / 密钥不符）抛 {@link AesGcmException}，调用方按「凭证不可用」处理；</li>
 *   <li>明文口令只允许存在于方法栈内，<b>禁止</b>进入日志或任何响应结构。</li>
 * </ul>
 */
public final class AesGcm {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private static final SecureRandom RANDOM = new SecureRandom();

    private AesGcm() {
    }

    /** 加密：随机生成 12 字节 IV，密文与 IV 分开返回（对应 ds_credential 两列） */
    public static Result encrypt(byte[] key, byte[] plaintext) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext);
            return new Result(iv, encrypted);
        } catch (Exception e) {
            throw new AesGcmException("加密失败：" + e.getMessage(), e);
        }
    }

    /** 解密：iv(12B) + cipher(含 tag) → 明文；失败抛 {@link AesGcmException} */
    public static byte[] decrypt(byte[] key, byte[] iv, byte[] cipherText) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            return cipher.doFinal(cipherText);
        } catch (Exception e) {
            throw new AesGcmException("解密失败（密文或密钥不匹配）", e);
        }
    }

    /** 解码 Base64 主密钥并校验长度（16/24/32 字节） */
    public static byte[] decodeKey(String base64Key) {
        byte[] key = Base64.getDecoder().decode(base64Key.trim());
        int len = key.length;
        if (len != 16 && len != 24 && len != 32) {
            throw new AesGcmException("凭证主密钥长度非法：" + len + " 字节（须为 16/24/32）");
        }
        return key;
    }

    /** 加密结果：iv 与密文分开（对应表的两列） */
    public record Result(byte[] iv, byte[] cipher) {
    }

    /** GCM 操作失败（密钥非法 / 密文被篡改） */
    public static class AesGcmException extends RuntimeException {
        public AesGcmException(String message, Throwable cause) {
            super(message, cause);
        }

        public AesGcmException(String message) {
            super(message);
        }
    }

}
