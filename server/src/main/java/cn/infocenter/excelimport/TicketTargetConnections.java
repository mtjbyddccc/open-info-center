package cn.infocenter.excelimport;

import cn.infocenter.common.crypto.SecretCodec;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.CredentialProperties;
import cn.infocenter.domain.entity.DsCredential;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.enums.CredStatus;
import cn.infocenter.domain.enums.CredType;
import cn.infocenter.domain.enums.DbType;
import cn.infocenter.mapper.DsCredentialMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/**
 * 工单目标库连接工具（V24 抽取）—— 凭证取用 / 解密 / 裸连接，
 * 工单执行器（{@code TicketExecutor}）与 Excel 导入执行器共用，避免驱动参数在两处漂移。
 *
 * <p>错误码口径与 {@code TicketExecutor} 一致：
 * CRED_MISSING / CRED_DISABLED / CRED_DECRYPT_FAILED / CONNECT_FAILED。
 */
final class TicketTargetConnections {

    /** 连接超时（秒），避免目标库不可达时长时间占用线程 */
    static final int CONNECT_TIMEOUT_SEC = 8;

    private TicketTargetConnections() {
    }

    /** 已解密的执行凭证 */
    record ExecCred(String username, String password) {
    }

    /**
     * 取 RW_EXEC 凭证并解密。
     *
     * @throws BizException 带 [错误码] 前缀的 RULE_VIOLATION（消息写进 ticket.error_msg 的口径）
     */
    static ExecCred loadExec(DsCredentialMapper credentialMapper,
                             CredentialProperties credentialProperties,
                             DsDatasource ds) {
        DsCredential cred;
        try {
            cred = credentialMapper.selectByDsIdAndType(ds.getId(), CredType.RW_EXEC);
        } catch (Exception e) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "CRED_QUERY_FAILED 读取执行凭证失败：" + brief(e));
        }
        if (cred == null) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "CRED_MISSING：该数据源未配置变更账号（RW_EXEC），无法执行变更");
        }
        if (cred.getStatus() != null && cred.getStatus() != CredStatus.ACTIVE) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "CRED_DISABLED：该数据源的变更账号已停用，请管理员处理");
        }
        String key = credentialProperties == null ? null : credentialProperties.getKey();
        String password;
        try {
            String pwd = SecretCodec.decode(cred.getSecretKeyId(), cred.getSecretIv(),
                    cred.getSecretCipher(), key);
            return new ExecCred(cred.getUsername(), pwd);
        } catch (SecretCodec.SecretUnavailableException e) {
            throw new BizException(ErrorCode.RULE_VIOLATION, "CRED_DECRYPT_FAILED：" + e.getMessage());
        }
    }

    /**
     * 直连目标库（裸连接，用完即关）—— 连接参数与 {@code TicketExecutor.openConnection} 同口径。
     */
    static Connection open(DsDatasource ds, ExecCred cred) throws SQLException {
        DbType type = ds.getDbType();
        String url;
        Properties props = new Properties();
        props.setProperty("user", cred.username() == null ? "" : cred.username());
        props.setProperty("password", cred.password() == null ? "" : cred.password());

        if (type == DbType.MYSQL) {
            url = "jdbc:mysql://" + ds.getHost() + ":" + ds.getPort() + "/" + ds.getDbName()
                    + "?useUnicode=true&characterEncoding=utf8&useSSL=false"
                    + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                    + "&connectTimeout=" + (CONNECT_TIMEOUT_SEC * 1000)
                    + "&socketTimeout=600000";
        } else if (type == DbType.SQLSERVER) {
            // mssql-jdbc 10+ 默认 encrypt=true，内网自签证书必须 trustServerCertificate
            url = "jdbc:sqlserver://" + ds.getHost() + ":" + ds.getPort()
                    + ";databaseName=" + ds.getDbName()
                    + ";loginTimeout=" + CONNECT_TIMEOUT_SEC
                    + ";encrypt=true;trustServerCertificate=true";
        } else {
            throw new IllegalStateException("不支持的数据库类型：" + type);
        }
        return DriverManager.getConnection(url, props);
    }

    /** 异常信息裁剪：去换行、截长度，避免写爆 error_msg 列 */
    static String brief(Throwable e) {
        String m = e.getMessage();
        if (m == null) {
            m = e.getClass().getSimpleName();
        }
        m = m.replaceAll("\\s+", " ").trim();
        return m.length() > 480 ? m.substring(0, 480) : m;
    }
}
