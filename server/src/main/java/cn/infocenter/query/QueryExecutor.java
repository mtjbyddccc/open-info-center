package cn.infocenter.query;

import cn.infocenter.common.crypto.AesGcm;
import cn.infocenter.config.CredentialProperties;
import cn.infocenter.domain.entity.DsCredential;
import cn.infocenter.domain.entity.DsDatasource;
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
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * 查询执行器 —— 用 {@code RO_READONLY} 账号在服务端代执行 SELECT。
 *
 * <p><b>客户端零直连</b>：只读账号密文从不下发客户端，只在本类内部解密使用。
 * 客户端拿到的只有结果集，没有任何连接信息。
 *
 * <p><b>只读是双保险</b>：
 * <ol>
 *   <li>调用前已由 {@link QueryExportService} 用词法判定全部为 SELECT；</li>
 *   <li>连接后还会 {@code SET SESSION TRANSACTION READ ONLY}（MySQL）/ 依赖账号本身只读（SQL Server）——
 *       即使解析被绕过，目标库也会拒绝写入。</li>
 * </ol>
 *
 * <p><b>资源上限</b>：{@code timeoutSec} 通过 {@code Statement.setQueryTimeout} 生效，
 * 由驱动在服务端侧中断；{@code maxRows} 通过 {@code setMaxRows} 生效，驱动侧就不再取更多行，
 * 避免把大结果集全量拉进 JVM 再截断（那样 OOM 风险不变）。
 */
@Component
public class QueryExecutor {

    private static final Logger log = LoggerFactory.getLogger(QueryExecutor.class);

    /** 慢查询阈值（毫秒），与审计口径一致 */
    public static final int SLOW_THRESHOLD_MS = 5000;

    private final DsCredentialMapper credentialMapper;
    private final CredentialProperties credentialProperties;

    public QueryExecutor(DsCredentialMapper credentialMapper, CredentialProperties credentialProperties) {
        this.credentialMapper = credentialMapper;
        this.credentialProperties = credentialProperties;
    }

    /**
     * 查询执行结果（内部载体，由 Service 转成对外的 {@code QueryResult}）。
     *
     * @param errorCode 非空表示失败（CRED_MISSING / CONNECT_FAILED / SQL_ERROR / KEY_MISSING …）
     */
    public record Outcome(boolean success,
                          List<String> cols,
                          List<List<Object>> rows,
                          boolean truncated,
                          int durationMs,
                          String errorCode,
                          String errorMsg) {
    }

    /**
     * 执行一条查询。
     *
     * @param sql        已由上层校验为只读的语句
     * @param timeoutSec 查询超时（秒），已夹过上限
     * @param maxRows    最大返回行数，已夹过上限
     */
    public Outcome query(DsDatasource ds, String sql, int timeoutSec, int maxRows) {
        DsCredential cred;
        try {
            cred = credentialMapper.selectByDsIdAndType(ds.getId(), CredType.RO_READONLY);
        } catch (Exception e) {
            return fail("CRED_QUERY_FAILED", "读取只读凭证失败：" + brief(e), 0);
        }
        if (cred == null) {
            return fail("CRED_MISSING",
                    "该数据源未配置只读查询账号（RO_READONLY），暂时无法查询，请联系管理员", 0);
        }
        if (cred.getStatus() != null && cred.getStatus() != CredStatus.ACTIVE) {
            return fail("CRED_DISABLED", "该数据源的只读账号已停用，请联系管理员", 0);
        }
        String key = credentialProperties == null ? null : credentialProperties.getKey();
        if (key == null || key.isBlank()) {
            return fail("KEY_MISSING",
                    "服务端未配置凭证主密钥（INFOCENTER_CREDENTIAL_KEY），无法解密只读账号", 0);
        }
        String password;
        try {
            password = new String(AesGcm.decrypt(AesGcm.decodeKey(key), cred.getSecretIv(), cred.getSecretCipher()),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            return fail("CRED_DECRYPT_FAILED", "只读账号凭证解密失败：" + brief(e), 0);
        }

        long start = System.currentTimeMillis();
        Connection conn = null;
        try {
            conn = openConnection(ds, cred.getUsername(), password);
        } catch (Exception e) {
            return fail("CONNECT_FAILED", "连接目标库失败：" + brief(e),
                    (int) (System.currentTimeMillis() - start));
        }

        try {
            // 双保险：即使上层判定被绕过，会话级只读也会让写语句失败
            enforceReadOnly(conn, ds.getDbType());

            List<String> cols = new ArrayList<>();
            List<List<Object>> rows = new ArrayList<>();
            boolean truncated = false;

            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(timeoutSec);
                // 多取一行用于判断是否被截断：能取到 maxRows+1 行说明还有更多
                st.setMaxRows(maxRows + 1);
                boolean hasResultSet = st.execute(sql);
                if (!hasResultSet) {
                    return fail("SQL_ERROR", "该语句没有返回结果集（查询通道只接受 SELECT）",
                            (int) (System.currentTimeMillis() - start));
                }
                try (ResultSet rs = st.getResultSet()) {
                    ResultSetMetaData md = rs.getMetaData();
                    int n = md.getColumnCount();
                    for (int i = 1; i <= n; i++) {
                        cols.add(md.getColumnLabel(i));
                    }
                    while (rs.next()) {
                        if (rows.size() >= maxRows) {
                            truncated = true;
                            break;
                        }
                        List<Object> row = new ArrayList<>(n);
                        for (int i = 1; i <= n; i++) {
                            row.add(normalizeValue(rs.getObject(i)));
                        }
                        rows.add(row);
                    }
                }
            }
            int duration = (int) (System.currentTimeMillis() - start);
            return new Outcome(true, cols, rows, truncated, duration, null, null);
        } catch (SQLException e) {
            int duration = (int) (System.currentTimeMillis() - start);
            String msg = brief(e);
            // 超时单独区分：MySQL 报「Query execution was interrupted」或 SQLTimeoutException
            if (e instanceof SQLTimeoutException || msg.contains("Timeout") || msg.contains("interrupted")) {
                return fail("TIMEOUT", "查询超时（超过 " + timeoutSec + " 秒已中断）：" + msg, duration);
            }
            return fail("SQL_ERROR", msg, duration);
        } catch (Exception e) {
            return fail("SQL_ERROR", brief(e), (int) (System.currentTimeMillis() - start));
        } finally {
            closeQuietly(conn);
        }
    }

    // ------------------------------------------------------------------
    // 元数据（库表结构浏览）
    // ------------------------------------------------------------------

    /**
     * 用 {@code RO_READONLY} 账号执行一条<b>平台内置</b>的元数据查询。
     *
     * <p>与 {@link #query} 的区别：SQL 由调用方（服务端）写死，不接受用户输入，
     * 因此不做 AST 判定；连接、只读、超时、结果归一化完全相同。
     *
     * <p>返回 {@code cols + rows} 两段；失败时 {@code errorCode} 非空。
     */
    public Outcome metadata(DsDatasource ds, String sql, int timeoutSec) {
        DsCredential cred;
        try {
            cred = credentialMapper.selectByDsIdAndType(ds.getId(), CredType.RO_READONLY);
        } catch (Exception e) {
            return fail("CRED_QUERY_FAILED", "读取只读凭证失败：" + brief(e), 0);
        }
        if (cred == null) {
            return fail("CRED_MISSING", "该数据源未配置只读账号（RO_READONLY），无法浏览表结构", 0);
        }
        if (cred.getStatus() != null && cred.getStatus() != CredStatus.ACTIVE) {
            return fail("CRED_DISABLED", "该数据源的只读账号已停用", 0);
        }
        String key = credentialProperties == null ? null : credentialProperties.getKey();
        if (key == null || key.isBlank()) {
            return fail("KEY_MISSING", "服务端未配置凭证主密钥（INFOCENTER_CREDENTIAL_KEY）", 0);
        }
        String password;
        try {
            password = new String(AesGcm.decrypt(AesGcm.decodeKey(key), cred.getSecretIv(), cred.getSecretCipher()),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            return fail("CRED_DECRYPT_FAILED", "只读账号凭证解密失败：" + brief(e), 0);
        }

        long start = System.currentTimeMillis();
        Connection conn = null;
        try {
            conn = openConnection(ds, cred.getUsername(), password);
        } catch (Exception e) {
            return fail("CONNECT_FAILED", "连接目标库失败：" + brief(e),
                    (int) (System.currentTimeMillis() - start));
        }
        try {
            List<String> cols = new ArrayList<>();
            List<List<Object>> rows = new ArrayList<>();
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(timeoutSec);
                st.setMaxRows(200_000);
                try (ResultSet rs = st.executeQuery(sql)) {
                    ResultSetMetaData md = rs.getMetaData();
                    int n = md.getColumnCount();
                    for (int i = 1; i <= n; i++) {
                        cols.add(md.getColumnLabel(i));
                    }
                    while (rs.next()) {
                        List<Object> row = new ArrayList<>(n);
                        for (int i = 1; i <= n; i++) {
                            row.add(normalizeValue(rs.getObject(i)));
                        }
                        rows.add(row);
                    }
                }
            }
            return new Outcome(true, cols, rows, false,
                    (int) (System.currentTimeMillis() - start), null, null);
        } catch (SQLException e) {
            return fail("SQL_ERROR", brief(e), (int) (System.currentTimeMillis() - start));
        } finally {
            closeQuietly(conn);
        }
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
                    + "&connectTimeout=8000&socketTimeout=35000"
                    // 只读账号理应无权写；加 true 让驱动侧也声明（对不支持该属性的服务端无副作用）
                    + "&readOnlyPropagatesToServer=true";
        } else if (type == DbType.SQLSERVER) {
            // SQL Server: mssql-jdbc 10+ 默认 encrypt=true，而内网库几乎都是自签证书，
            // 不显式 trustServerCertificate=true 会直接 PKIX path building failed。
            // 这些库都在受控内网、且连接已由平台统一管控，信任自签证书是可接受的风险。
            url = "jdbc:sqlserver://" + ds.getHost() + ":" + ds.getPort()
                    + ";databaseName=" + ds.getDbName() + ";loginTimeout=8"
                    + ";encrypt=true;trustServerCertificate=true";
            props.setProperty("applicationIntent", "ReadOnly");
        } else {
            throw new IllegalStateException("不支持的数据库类型：" + type);
        }

        try {
            Connection c = DriverManager.getConnection(url, props);
            c.setReadOnly(true);
            return c;
        } catch (SQLException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("No suitable driver")) {
                throw new IllegalStateException("目标库驱动未安装（" + type + "）", e);
            }
            throw e;
        }
    }

    /** MySQL 显式声明会话只读；SQL Server 依赖账号权限 + applicationIntent=ReadOnly */
    private void enforceReadOnly(Connection conn, DbType type) {
        if (type != DbType.MYSQL) {
            return;
        }
        try (Statement st = conn.createStatement()) {
            st.execute("SET SESSION TRANSACTION READ ONLY");
        } catch (SQLException e) {
            // 部分托管实例不允许改会话变量：不阻断查询，只记日志（账号本身已只读）
            log.debug("设置会话只读失败（忽略）：{}", e.getMessage());
        }
    }

    private void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException e) {
                log.debug("关闭查询连接失败：{}", e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /**
     * 值规范化：把 JDBC 返回的驱动私有类型压成 JSON 友好的形态。
     *
     * <p>不处理会在 Jackson 序列化时把 {@code byte[]} 变成 Base64 甚至报错，
     * {@code Timestamp} 也会带时区歧义 —— 统一转字符串最稳妥。
     */
    private Object normalizeValue(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof byte[] bytes) {
            return "0x" + toHex(bytes);
        }
        if (v instanceof java.sql.Timestamp || v instanceof java.sql.Date || v instanceof java.sql.Time
                || v instanceof java.time.temporal.Temporal) {
            return v.toString();
        }
        if (v instanceof Number || v instanceof Boolean || v instanceof String) {
            return v;
        }
        // BigDecimal 等保留数值语义
        if (v instanceof java.math.BigDecimal bd) {
            return bd;
        }
        return v.toString();
    }

    private String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private Outcome fail(String code, String msg, int duration) {
        return new Outcome(false, List.of(), List.of(), false, duration, code, msg);
    }

    /** 异常信息裁剪：去换行、截断，避免写爆 error_msg 列 */
    private String brief(Exception e) {
        String m = e.getMessage();
        if (m == null) {
            m = e.getClass().getSimpleName();
        }
        m = m.replaceAll("\\s+", " ").trim();
        return m.length() > 480 ? m.substring(0, 480) : m;
    }
}
