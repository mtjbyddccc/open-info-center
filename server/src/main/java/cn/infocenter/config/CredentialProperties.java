package cn.infocenter.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 数据源凭证主密钥配置（{@code infocenter.credential.*}）。
 *
 * <p>主密钥为 Base64 编码的 16/24/32 字节（AES-128/192/256-GCM），用于
 * {@code ds_credential.secret_cipher} 的加解密。走环境变量 {@code INFOCENTER_CREDENTIAL_KEY} 注入，
 * 仓库内不落明文。
 *
 * <p><b>不做启动 fail-fast</b>（与 JWT 密钥不同）：演示 / 流程自测环境可以不配主密钥，
 * 此时工单执行环节会因「凭证主密钥未配置」走失败语义（记入 {@code ticket.error_msg}），
 * 而不是整个应用无法启动。轮换主密钥等于作废全部已加密凭证，必须配合重新录入凭证。
 */
@Data
@ConfigurationProperties(prefix = "infocenter.credential")
public class CredentialProperties {

    /** Base64 编码的 AES 主密钥（16/24/32 字节） */
    private String key;
}
