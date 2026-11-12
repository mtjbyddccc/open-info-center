package cn.infocenter.mapper;

import cn.infocenter.domain.entity.DsCredential;
import cn.infocenter.domain.enums.CredStatus;
import cn.infocenter.domain.enums.CredType;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code ds_credential} 数据访问。
 *
 * <p>SQL 全部写在 {@code resources/mapper/DsCredentialMapper.xml}（显式 SQL，可审计）。
 *
 * <p><b>安全约束</b>：本表含口令密文。{@code RW_EXEC} / {@code RW_ADMIN} 凭证
 * <b>绝不下发客户端</b>，只由服务端 Executor 在服务端直连使用；
 * 只有 {@code RO_READONLY} 可下发客户端，且仅驻留内存不落盘。
 */
public interface DsCredentialMapper {

    /** 按主键查询 */
    DsCredential selectById(@Param("id") Long id);

    /** 查询某数据源的全部凭证 */
    List<DsCredential> selectByDsId(@Param("dsId") Long dsId);

    /** 按数据源 + 账号类型查询（同一数据源同一类型应只有一条 ACTIVE） */
    DsCredential selectByDsIdAndType(@Param("dsId") Long dsId, @Param("credType") CredType credType);

    /**
     * 新增凭证。
     *
     * @return 受影响行数
     */
    int insert(@Param("cred") DsCredential cred);

    /**
     * 轮换口令：更新账号名、密文、IV、密钥版本，并置 {@code last_rotated_at} 与轮换操作人。
     *
     * @param rotateBy 轮换操作人（→ sys_user.id）
     * @return 受影响行数
     */
    int updateSecret(@Param("id") Long id,
                     @Param("username") String username,
                     @Param("secretCipher") byte[] secretCipher,
                     @Param("secretIv") byte[] secretIv,
                     @Param("secretKeyId") String secretKeyId,
                     @Param("rotateBy") Long rotateBy);

    /** 更新凭证状态（ACTIVE / ROTATING / DISABLED） */
    int updateStatus(@Param("id") Long id, @Param("status") CredStatus status);
}
