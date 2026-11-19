package cn.infocenter.admin;

import cn.infocenter.domain.enums.DbType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 数据源连通性测试器 —— 管理台「登记数据源」弹窗的「测试连接」按钮。
 *
 * <p><b>为什么单独一个类而不是复用 {@code QueryExecutor#openConnection}</b>：
 * 那个方法吃的是<b>已落库</b>的 {@code DsDatasource} 实体，而登记弹窗测试的是
 * <b>还没保存</b>的表单值（可能连编码都还没填）。两者输入形态不同，硬塞会逼着
 * 上游先造一个假实体。
 *
 * <p><b>安全约束</b>：
 * <ul>
 *   <li>超时一律压短（连接 5s、查询 5s）—— 测试连接卡住 30 秒的管理员体验是灾难；</li>
 *   <li>成功后只回「耗时 / 库版本 / 当前账号」，<b>不回任何口令</b>；</li>
 *   <li>失败时把驱动异常的原始信息带出去 —— 管理员要的是「密码错」还是「端口不通」，
 *       笼统的「连接失败」等于没测。</li>
 * </ul>
 */
@Component
public class DatasourceConnectionTester {

    private static final Logger log = LoggerFactory.getLogger(DatasourceConnectionTester.class);

    /** 连接超时（秒）：内网正常库都是毫秒级，5 秒还没通基本就是地址或防火墙问题 */
    private static final int CONNECT_TIMEOUT_SEC = 5;
    /** 校验查询超时（秒） */
    private static final int QUERY_TIMEOUT_SEC = 5;

    /**
     * 测试结果。
     *
     * @param ok          是否连上
     * @param durationMs  从发起到拿到结果的耗时
     * @param dbVersion   目标库版本（连上才有）
     * @param username    实际使用的账号（连上才有）
     * @param errorType   失败分类，便于前端区分展示
     * @param errorMsg    失败原因（驱动原文，已截断）
     */
    public record Result(boolean ok, long durationMs, String dbVersion, String username,
                         String errorType, String errorMsg) {

        public static Result fail(long ms, String type, String msg) {
            return new Result(false, ms, null, null, type, msg);
        }
    }

    /**
     * 用临时参数试连一次。
     *
     * @param dbType   MYSQL / SQLSERVER
     * @param host     主机
     * @param port     端口
     * @param dbName   库名
     * @param username 账号
     * @param password 口令
     */
    public Result test(String dbType, String host, Integer port, String dbName,
                       String username, String password) {
        long start = System.currentTimeMillis();
        if (host == null || host.isBlank()) {
            return Result.fail(0, "INVALID_PARAM", "主机地址为空");
        }
        if (dbName == null || dbName.isBlank()) {
            return Result.fail(0, "INVALID_PARAM", "库名为空");
        }

        DbType type;
        try {
            type = DbType.valueOf(dbType == null ? "" : dbType.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return Result.fail(0, "INVALID_PARAM", "不支持的数据库类型：" + dbType);
        }

        int p = port == null ? defaultPort(type) : port;
        String url = buildUrl(type, host.trim(), p, dbName.trim());

        Properties props = new Properties();
        props.setProperty("user", username == null ? "" : username);
        props.setProperty("password", password == null ? "" : password);

        try (Connection conn = DriverManager.getConnection(url, props)) {
            conn.setReadOnly(true);
            String version = readVersion(conn);
            long ms = System.currentTimeMillis() - start;
            log.info("数据源连通性测试成功：{}:{} / {} / user={} / {}ms", host, p, dbName, username, ms);
            return new Result(true, ms, version, username, null, null);
        } catch (SQLException e) {
            long ms = System.currentTimeMillis() - start;
            String raw = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.info("数据源连通性测试失败：{}:{} / {} / {}", host, p, dbName, raw);
            return Result.fail(ms, classify(e), brief(raw, 400));
        } catch (Exception e) {
            long ms = System.currentTimeMillis() - start;
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (msg.contains("No suitable driver")) {
                return Result.fail(ms, "DRIVER_MISSING",
                        "目标库驱动未安装（" + type + "），请检查服务端依赖");
            }
            return Result.fail(ms, "UNKNOWN", brief(msg, 400));
        }
    }

    // ------------------------------------------------------------------

    private static int defaultPort(DbType type) {
        return type == DbType.MYSQL ? 3306 : 1433;
    }

    /**
     * 按库类型拼 JDBC URL。
     *
     * <p>参数与 {@code QueryExecutor} 保持一致 —— 否则会出现「测试连接通过、实际查询失败」
     * 这种最难排查的情况（典型差异：SQL Server 不加 {@code trustServerCertificate}
     * 时测试也会 PKIX 失败，两边都没配就一起失败，配了一边才是最坑的）。
     */
    private static String buildUrl(DbType type, String host, int port, String dbName) {
        if (type == DbType.MYSQL) {
            return "jdbc:mysql://" + host + ":" + port + "/" + dbName
                    + "?useUnicode=true&characterEncoding=utf8&useSSL=false"
                    + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                    + "&connectTimeout=" + (CONNECT_TIMEOUT_SEC * 1000)
                    + "&socketTimeout=" + (QUERY_TIMEOUT_SEC * 1000);
        }
        return "jdbc:sqlserver://" + host + ":" + port
                + ";databaseName=" + dbName
                + ";loginTimeout=" + CONNECT_TIMEOUT_SEC
                + ";encrypt=true;trustServerCertificate=true";
    }

    /**
     * 读库版本。
     *
     * <p>版本号是「真的连到对的库」最直接的证据 —— 只测通不通的话，
     * 连到一台同名端口的机器也会显示成功。
     */
    private static String readVersion(Connection conn) {
        try (Statement st = conn.createStatement()) {
            st.setQueryTimeout(QUERY_TIMEOUT_SEC);
            try (ResultSet rs = st.executeQuery("SELECT VERSION()")) {
                if (rs.next()) {
                    return brief(rs.getString(1), 120);
                }
            }
        } catch (SQLException ignore) {
            // MySQL 的 VERSION() 在 SQL Server 上不存在，换一条重试
        }
        try (Statement st = conn.createStatement()) {
            st.setQueryTimeout(QUERY_TIMEOUT_SEC);
            try (ResultSet rs = st.executeQuery("SELECT @@VERSION AS v")) {
                if (rs.next()) {
                    // @@VERSION 是长串（含版权与补丁号），只取第一行前半段
                    String v = rs.getString("v");
                    return v == null ? null : brief(v.split("\n")[0].trim(), 120);
                }
            }
        } catch (SQLException e) {
            // 拿不到版本不影响连接结论，退回元数据里的产品名
            try {
                DatabaseMetaData md = conn.getMetaData();
                return md.getDatabaseProductName() + " " + md.getDatabaseProductVersion();
            } catch (SQLException ignore) {
                return null;
            }
        }
        return null;
    }

    /**
     * 把驱动异常归成人能看懂的几类。
     *
     * <p>分类只用于前端提示语，真正的排查信息仍在 {@code errorMsg} 里，
     * 不做「把原文吞掉只给一句友好话」这种事。
     *
     * <p><b>必须同时匹配中英文</b>：mssql-jdbc 的本地化消息是
     * 「用户 'sa' 登录失败。」，MySQL 驱动则是英文 {@code Access denied for user}。
     * 只写英文关键词时，SQL Server 的密码错误会被归到兜底的 SQL_ERROR，
     * 管理员看到的就是一句毫无指向的「连接失败」。
     */
    private static String classify(SQLException e) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        if (state.startsWith("28")
                || msg.contains("password")
                || msg.contains("login failed")
                || msg.contains("access denied")
                || msg.contains("登录失败")
                || msg.contains("密码")
                || msg.contains("拒绝访问")
                || msg.contains("用户身份验证失败")) {
            return "AUTH_FAILED";
        }
        if (state.startsWith("08")
                || msg.contains("connection refused")
                || msg.contains("unknown host")
                || msg.contains("timed out")
                || msg.contains("connect timed out")
                || msg.contains("连接失败")
                || msg.contains("连接超时")
                || msg.contains("拒绝")) {
            return "UNREACHABLE";
        }
        if (msg.contains("unknown database")
                || msg.contains("cannot open database")
                || msg.contains("invalid catalog")
                || (msg.contains("数据库") && msg.contains("不存在"))
                || msg.contains("无法打开")) {
            return "DB_NOT_FOUND";
        }
        return "SQL_ERROR";
    }

    private static String brief(String s, int max) {
        if (s == null) {
            return null;
        }
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }

    /** 供前端展示的分类型提示（与 {@link #classify} 一一对应） */
    public static Map<String, String> hintOf(String errorType) {
        Map<String, String> m = new LinkedHashMap<>();
        switch (errorType == null ? "" : errorType) {
            case "AUTH_FAILED" -> m.put("hint", "账号或口令错误，请核对只读账号");
            case "UNREACHABLE" -> m.put("hint", "网络不通或端口未开放，请检查主机地址、端口与防火墙");
            case "DB_NOT_FOUND" -> m.put("hint", "库名不存在，请核对目标库实例上的实际库名");
            case "DRIVER_MISSING" -> m.put("hint", "服务端缺少该类型数据库驱动");
            case "INVALID_PARAM" -> m.put("hint", "连接参数不完整");
            default -> m.put("hint", "连接失败，详见原始错误");
        }
        return m;
    }
}
