package cn.infocenter.ticket;

import cn.infocenter.common.crypto.AesGcm;
import cn.infocenter.config.CredentialProperties;
import cn.infocenter.domain.entity.DsCredential;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.TicketSql;
import cn.infocenter.domain.enums.CredStatus;
import cn.infocenter.domain.enums.CredType;
import cn.infocenter.domain.enums.DbType;
import cn.infocenter.mapper.DsCredentialMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;

/**
 * 工单语句执行器 —— 用<b>服务端独占</b>的变更执行账号直连目标库执行 SQL。
 *
 * <p><b>账号分离</b>：客户端拿到的是只读账号（{@code RO_READONLY}），
 * 变更执行用 {@code RW_EXEC}，该凭证<b>从不下发客户端</b>，只在本类内部解密使用。
 *
 * <p><b>失败语义优先于执行成功</b>：本类最重要的职责是「无论如何都要给出准确的失败原因」，
 * 而不是「尽力跑通」。因此下列情况都收敛为一条带错误码的失败结果，绝不静默跳过：
 * <ul>
 *   <li>凭证不存在 / 已停用 / 主密钥未配置 → {@code CRED_MISSING} / {@code CRED_DISABLED} / {@code KEY_MISSING}</li>
 *   <li>目标库不可达 / 认证失败 → {@code CONNECT_FAILED}</li>
 *   <li>单条语句执行报错 → {@code SQL_ERROR}，后续语句标 {@code SKIPPED}</li>
 * </ul>
 *
 * <p><b>事务边界</b>：纯 DML 走单事务，任一失败整体回滚（契约 §8.1 第 3 条）；
 * 含 DDL 时逐条执行、失败即停（DDL 在各库都是隐式提交，无法回滚）。
 */
@Component
public class TicketExecutor {

    private static final Logger log = LoggerFactory.getLogger(TicketExecutor.class);

    /** 连接超时（秒），避免目标库不可达时长时间占用线程 */
    private static final int CONNECT_TIMEOUT_SEC = 8;

    private final DsCredentialMapper credentialMapper;
    private final CredentialProperties credentialProperties;

    public TicketExecutor(DsCredentialMapper credentialMapper, CredentialProperties credentialProperties) {
        this.credentialMapper = credentialMapper;
        this.credentialProperties = credentialProperties;
    }

    /** 单条语句的执行结果 */
    public record StmtResult(TicketSql sql, boolean success, long affectedRows,
                             String errorCode, String errorMsg, int durationMs) {
    }

    /** 整单执行结果 */
    public record ExecOutcome(boolean success, String errorMsg, List<StmtResult> results) {
    }

    /**
     * 执行整单语句。
     *
     * <p>调用前工单必须已置 {@code EXECUTING}；本方法只负责「执行 + 回写单条结果」，
     * 不改工单状态（终态由 {@link TicketService} 收尾，保证审计顺序正确）。
     *
     * @param ds    目标数据源
     * @param sqls  待执行语句（按 seqNo 升序）
     */
    public ExecOutcome execute(DsDatasource ds, List<TicketSql> sqls) {
        if (sqls == null || sqls.isEmpty()) {
            return new ExecOutcome(false, "工单没有可执行的语句", List.of());
        }

        // ① 取凭证 + 解密
        DsCredential cred;
        String password;
        try {
            cred = credentialMapper.selectByDsIdAndType(ds.getId(), CredType.RW_EXEC);
        } catch (Exception e) {
            return failAll(sqls, "CRED_QUERY_FAILED", "读取执行凭证失败：" + brief(e));
        }
        if (cred == null) {
            return failAll(sqls, "CRED_MISSING",
                    "该数据源未配置变更执行账号（RW_EXEC），无法执行变更");
        }
        if (cred.getStatus() != null && cred.getStatus() != CredStatus.ACTIVE) {
            return failAll(sqls, "CRED_DISABLED",
                    "该数据源的变更执行账号已停用，请管理员处理");
        }
        String key = credentialProperties == null ? null : credentialProperties.getKey();
        if (key == null || key.isBlank()) {
            return failAll(sqls, "KEY_MISSING",
                    "服务端未配置凭证主密钥（INFOCENTER_CREDENTIAL_KEY），无法解密执行账号");
        }
        try {
            byte[] raw = AesGcm.decrypt(
                    AesGcm.decodeKey(key), cred.getSecretIv(), cred.getSecretCipher());
            password = new String(raw, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return failAll(sqls, "CRED_DECRYPT_FAILED", "执行账号凭证解密失败：" + brief(e));
        }

        // ② 连接目标库
        boolean hasDdl = sqls.stream().anyMatch(s ->
                s.getStatementType() == cn.infocenter.domain.enums.StatementType.DDL);
        Connection conn = null;
        try {
            conn = openConnection(ds, cred.getUsername(), password);
        } catch (Exception e) {
            return failAll(sqls, "CONNECT_FAILED", "连接目标库失败：" + brief(e));
        }

        // ③ 逐条执行
        try {
            return hasDdl
                    ? executeSequential(conn, sqls)
                    : executeInTransaction(conn, sqls);
        } finally {
            closeQuietly(conn);
        }
    }

    /** 纯 DML：单事务，任一失败整体回滚，其余语句标 SKIPPED */
    private ExecOutcome executeInTransaction(Connection conn, List<TicketSql> sqls) {
        java.util.List<StmtResult> results = new java.util.ArrayList<>();
        boolean oldAutoCommit;
        try {
            oldAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
        } catch (SQLException e) {
            return failAll(sqls, "TX_BEGIN_FAILED", "开启事务失败：" + brief(e));
        }

        String failMsg = null;
        int failIndex = -1;
        for (int i = 0; i < sqls.size(); i++) {
            TicketSql one = sqls.get(i);
            long start = System.currentTimeMillis();
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(CONNECT_TIMEOUT_SEC * 4);
                boolean hasResultSet = st.execute(one.getSqlText());
                long affected = hasResultSet ? 0L : Math.max(st.getUpdateCount(), 0);
                results.add(new StmtResult(one, true, affected, null, null,
                        (int) (System.currentTimeMillis() - start)));
            } catch (Exception e) {
                failMsg = brief(e);
                failIndex = i;
                results.add(new StmtResult(one, false, 0, "SQL_ERROR", failMsg,
                        (int) (System.currentTimeMillis() - start)));
                break;
            }
        }

        if (failIndex >= 0) {
            // 整体回滚：已成功的语句实际未生效，如实标注为回滚
            try {
                conn.rollback();
            } catch (SQLException ignore) {
                // 回滚失败不影响「本次执行失败」的结论
            }
            java.util.List<StmtResult> rolled = new java.util.ArrayList<>();
            for (int i = 0; i < results.size(); i++) {
                StmtResult r = results.get(i);
                if (i < failIndex) {
                    rolled.add(new StmtResult(r.sql(), false, 0, "ROLLED_BACK",
                            "同批后续语句失败，本语句已随事务回滚", r.durationMs()));
                } else {
                    rolled.add(r);
                }
            }
            for (int i = failIndex + 1; i < sqls.size(); i++) {
                rolled.add(new StmtResult(sqls.get(i), false, 0, "SKIPPED",
                        "前序语句失败，未执行", 0));
            }
            return new ExecOutcome(false, "第 " + (failIndex + 1) + " 条语句失败：" + failMsg, rolled);
        }

        try {
            conn.commit();
            conn.setAutoCommit(oldAutoCommit);
        } catch (SQLException e) {
            return failAll(sqls, "TX_COMMIT_FAILED", "提交事务失败：" + brief(e));
        }
        return new ExecOutcome(true, null, results);
    }

    /** 含 DDL：逐条自动提交，失败即停，后续标 SKIPPED，断点写 errorMsg */
    private ExecOutcome executeSequential(Connection conn, List<TicketSql> sqls) {
        java.util.List<StmtResult> results = new java.util.ArrayList<>();
        String failMsg = null;
        int failIndex = -1;
        for (int i = 0; i < sqls.size(); i++) {
            TicketSql one = sqls.get(i);
            long start = System.currentTimeMillis();
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(CONNECT_TIMEOUT_SEC * 4);
                boolean hasResultSet = st.execute(one.getSqlText());
                long affected = hasResultSet ? 0L : Math.max(st.getUpdateCount(), 0);
                results.add(new StmtResult(one, true, affected, null, null,
                        (int) (System.currentTimeMillis() - start)));
            } catch (Exception e) {
                failMsg = brief(e);
                failIndex = i;
                results.add(new StmtResult(one, false, 0, "SQL_ERROR", failMsg,
                        (int) (System.currentTimeMillis() - start)));
                break;
            }
        }
        if (failIndex >= 0) {
            for (int i = failIndex + 1; i < sqls.size(); i++) {
                results.add(new StmtResult(sqls.get(i), false, 0, "SKIPPED",
                        "前序 DDL 失败，未执行", 0));
            }
            return new ExecOutcome(false,
                    "第 " + (failIndex + 1) + " 条语句（DDL）失败，已停止：" + failMsg, results);
        }
        return new ExecOutcome(true, null, results);
    }

    // ------------------------------------------------------------------
    // 连接
    // ------------------------------------------------------------------

    private Connection openConnection(DsDatasource ds, String username, String password) throws Exception {
        DbType type = ds.getDbType();
        String url;
        Properties props = new Properties();
        props.setProperty("user", username == null ? "" : username);
        props.setProperty("password", password == null ? "" : password);

        if (type == DbType.MYSQL) {
            url = "jdbc:mysql://" + ds.getHost() + ":" + ds.getPort() + "/" + ds.getDbName()
                    + "?useUnicode=true&characterEncoding=utf8&useSSL=false"
                    + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                    + "&connectTimeout=" + (CONNECT_TIMEOUT_SEC * 1000)
                    + "&socketTimeout=" + (CONNECT_TIMEOUT_SEC * 4 * 1000);
        } else if (type == DbType.SQLSERVER) {
            // SQL Server: mssql-jdbc 10+ 默认 encrypt=true，而内网库几乎都是自签证书，
            // 不显式 trustServerCertificate=true 会直接 PKIX path building failed。
            url = "jdbc:sqlserver://" + ds.getHost() + ":" + ds.getPort()
                    + ";databaseName=" + ds.getDbName()
                    + ";loginTimeout=" + CONNECT_TIMEOUT_SEC
                    + ";encrypt=true;trustServerCertificate=true";
        } else {
            throw new IllegalStateException("不支持的数据库类型：" + type);
        }

        try {
            return DriverManager.getConnection(url, props);
        } catch (SQLException e) {
            // SQL Server 驱动未引入时给出可读原因，而不是 NPE
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("No suitable driver")) {
                throw new IllegalStateException("目标库驱动未安装（" + type + "）", e);
            }
            throw e;
        }
    }

    private void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException e) {
                log.debug("关闭目标库连接失败：{}", e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /** 全部语句标记为同一条失败原因（凭证 / 连接阶段失败） */
    private ExecOutcome failAll(List<TicketSql> sqls, String code, String msg) {
        java.util.List<StmtResult> results = new java.util.ArrayList<>();
        for (TicketSql s : sqls) {
            results.add(new StmtResult(s, false, 0, code, msg, 0));
        }
        return new ExecOutcome(false, msg, results);
    }

    /** 异常信息裁剪：去掉换行、截断长度，避免写爆 {@code error_msg} 列 */
    private String brief(Exception e) {
        String m = e.getMessage();
        if (m == null) {
            m = e.getClass().getSimpleName();
        }
        m = m.replaceAll("\\s+", " ").trim();
        return m.length() > 480 ? m.substring(0, 480) : m;
    }
}
