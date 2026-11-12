package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.CredStatus;
import cn.infocenter.domain.enums.CredType;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 数据源凭证（{@code ds_credential}）—— 数据源的三类账号凭证（账号分离）。
 *
 * <p>用途：按 {@link CredType} 分离只读账号与写账号，口令以 AES-256-GCM 密文存储，
 * 密钥版本由 {@code secretKeyId} 标识以支持轮换。
 *
 * <p><b>安全约束（硬红线）</b>：{@code RW_EXEC} / {@code RW_ADMIN} 账号<b>绝不下发客户端</b>，
 * 仅由服务端 Executor 在服务端直连使用（工单执行 / 视图代理 / 收敛 / 审计采集）；
 * 只有 {@code RO_READONLY} 可下发客户端，且仅驻留内存不落盘。
 * 因此 {@link #secretCipher} / {@link #secretIv} 标注了 {@link JsonIgnore}，做序列化层面的纵深防御，
 * 避免实体被直接序列化进响应体时泄露密文。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DsCredential {

    /** 主键 */
    private Long id;

    /** → ds_datasource.id */
    private Long dsId;

    /** RO_READONLY/RW_EXEC/RW_ADMIN */
    private CredType credType;

    /** 数据库账号名 */
    private String username;

    /** AES-256-GCM 密文（绝不下发客户端，仅服务端 Executor 使用） */
    @JsonIgnore
    private byte[] secretCipher;

    /** GCM IV（绝不下发客户端，仅服务端 Executor 使用） */
    @JsonIgnore
    private byte[] secretIv;

    /** 密钥版本标识，支持轮换 */
    private String secretKeyId;

    /** ACTIVE/ROTATING/DISABLED */
    private CredStatus status;

    /** 上次轮换时间 */
    private LocalDateTime lastRotatedAt;

    /** 轮换操作人（→ sys_user.id） */
    private Long rotateBy;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}
