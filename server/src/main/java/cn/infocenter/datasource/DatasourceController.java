package cn.infocenter.datasource;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SysUserDsGrant;
import cn.infocenter.domain.enums.DbType;
import cn.infocenter.domain.enums.DsStatus;
import cn.infocenter.datasource.dto.DataSourceView;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SysUserDsGrantMapper;
import cn.infocenter.query.QueryExecutor;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据源接口（Phase 1 只提供「当前用户可见的数据源清单」）。
 *
 * <p><b>这是第一道闸门（L-B 维度：人 × 库 × 表）</b>：
 * 没授权 = 完全看不见 —— 不下发清单、不下发凭证、提单页不可选、服务端二次校验拒绝。
 *
 * <p>清单里<b>不含任何凭证</b>：模型 B 下所有 SQL 都经服务端执行，
 * 客户端拿不到数据库账号密码（见 {@link DataSourceView} 的说明）。
 */
@RestController
@RequestMapping("/api/v1/datasources")
public class DatasourceController {

    private final DsDatasourceMapper dsDatasourceMapper;
    private final SysUserDsGrantMapper sysUserDsGrantMapper;
    private final QueryExecutor queryExecutor;

    public DatasourceController(DsDatasourceMapper dsDatasourceMapper,
                                SysUserDsGrantMapper sysUserDsGrantMapper,
                                QueryExecutor queryExecutor) {
        this.dsDatasourceMapper = dsDatasourceMapper;
        this.sysUserDsGrantMapper = sysUserDsGrantMapper;
        this.queryExecutor = queryExecutor;
    }

    /**
     * 当前用户可见的数据源清单。
     *
     * <p>过滤条件：{@code sys_user_ds_grant} 中 {@code can_query=1} 或 {@code can_submit=1} 的库，
     * 且数据源本身处于启用状态。
     */
    @GetMapping
    @RequiresPerm(ClientPerms.WB)
    public ApiResponse<List<DataSourceView>> listForCurrentUser() {
        LoginUser user = CurrentUserHolder.require();

        List<SysUserDsGrant> grants = sysUserDsGrantMapper.selectByUserId(user.userId());
        if (grants == null || grants.isEmpty()) {
            return ApiResponse.ok(List.of());
        }

        // 按数据源聚合授权：可查询 / 可提单 / 已授权表
        Map<Long, GrantAgg> agg = new LinkedHashMap<>();
        for (SysUserDsGrant g : grants) {
            if (g.getDsId() == null) {
                continue;
            }
            boolean canQuery = Boolean.TRUE.equals(g.getCanQuery());
            boolean canSubmit = Boolean.TRUE.equals(g.getCanSubmit());

            GrantAgg a = agg.computeIfAbsent(g.getDsId(), k -> new GrantAgg());
            if (canQuery) {
                a.canQuery = true;
            }
            if (canSubmit) {
                a.canSubmit = true;
            }
            // 只把「实际可用」的表计入已授权清单：
            // 被收回（can_query=0 且 can_submit=0）的精确表行不能算作已授权，
            // 否则客户端会误以为还能访问该表（见 selftest S2 · T2.3「精确行更严」）。
            if (g.getTableName() != null && !g.getTableName().isBlank() && (canQuery || canSubmit)) {
                a.tables.add(g.getTableName());
            }
        }

        List<Long> dsIds = new ArrayList<>(agg.keySet());
        if (dsIds.isEmpty()) {
            return ApiResponse.ok(List.of());
        }

        List<DsDatasource> datasources = dsDatasourceMapper.selectByIds(dsIds);
        List<DataSourceView> result = new ArrayList<>();
        for (DsDatasource ds : datasources) {
            if (ds.getStatus() != DsStatus.ENABLED) {
                continue;
            }
            GrantAgg a = agg.get(ds.getId());
            if (a == null) {
                continue;
            }
            result.add(new DataSourceView(
                    ds.getId(),
                    ds.getDsCode(),
                    ds.getDsName(),
                    ds.getDbType() == null ? null : ds.getDbType().name(),
                    ds.getHost(),
                    ds.getPort(),
                    ds.getDbName(),
                    ds.getTier() == null ? null : ds.getTier().name(),
                    ds.getExportRowThreshold(),
                    a.canQuery,
                    a.canSubmit,
                    List.copyOf(a.tables),
                    ds.getRemark()));
        }
        return ApiResponse.ok(result);
    }

    /**
     * 库表结构浏览：数据源下的全部表（含列数）。
     *
     * <p>用服务端只读账号查 {@code information_schema}，不连接客户端 ——
     * 客户端拿到的只有表名清单，没有任何连接信息。
     *
     * <p>先过第一道闸门：没有该库授权的人连表名都不该看见。
     */
    @GetMapping("/{dsId}/tables")
    @RequiresPerm(ClientPerms.WB)
    public ApiResponse<List<Map<String, Object>>> listTables(@PathVariable Long dsId) {
        LoginUser user = CurrentUserHolder.require();
        DsDatasource ds = requireGrantedDs(user.userId(), dsId);

        String sql;
        if (ds.getDbType() == DbType.SQLSERVER) {
            String schema = ds.getSchemaName() == null || ds.getSchemaName().isBlank()
                    ? null : ds.getSchemaName();
            sql = "SELECT TABLE_SCHEMA, TABLE_NAME, COUNT(*) AS COL_CNT FROM INFORMATION_SCHEMA.COLUMNS"
                    + (schema == null ? "" : " WHERE TABLE_SCHEMA = '" + esc(schema) + "'")
                    + " GROUP BY TABLE_SCHEMA, TABLE_NAME ORDER BY TABLE_SCHEMA, TABLE_NAME";
        } else {
            sql = "SELECT TABLE_SCHEMA, TABLE_NAME, COUNT(*) AS COL_CNT FROM information_schema.COLUMNS"
                    + " WHERE TABLE_SCHEMA = DATABASE()"
                    + " GROUP BY TABLE_SCHEMA, TABLE_NAME ORDER BY TABLE_NAME";
        }

        QueryExecutor.Outcome out = queryExecutor.metadata(ds, sql, 15);
        if (!out.success()) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "读取表清单失败：" + (out.errorMsg() == null ? out.errorCode() : out.errorMsg()));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (List<Object> row : out.rows()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schema", row.get(0));
            m.put("table", row.get(1));
            m.put("columnCount", row.get(2));
            items.add(m);
        }
        return ApiResponse.ok(items);
    }

    /**
     * 单表字段清单（工作台展开表时按需拉取，避免一次拉全库上万字段）。
     */
    @GetMapping("/{dsId}/tables/{tableName}/columns")
    @RequiresPerm(ClientPerms.WB)
    public ApiResponse<List<Map<String, Object>>> listColumns(@PathVariable Long dsId,
                                                             @PathVariable String tableName) {
        LoginUser user = CurrentUserHolder.require();
        DsDatasource ds = requireGrantedDs(user.userId(), dsId);

        String sql;
        if (ds.getDbType() == DbType.SQLSERVER) {
            String schema = ds.getSchemaName() == null || ds.getSchemaName().isBlank()
                    ? null : ds.getSchemaName();
            sql = "SELECT COLUMN_NAME, DATA_TYPE, IS_NULLABLE, ORDINAL_POSITION FROM INFORMATION_SCHEMA.COLUMNS"
                    + " WHERE TABLE_NAME = '" + esc(tableName) + "'"
                    + (schema == null ? "" : " AND TABLE_SCHEMA = '" + esc(schema) + "'")
                    + " ORDER BY ORDINAL_POSITION";
        } else {
            sql = "SELECT COLUMN_NAME, DATA_TYPE, IS_NULLABLE, ORDINAL_POSITION FROM information_schema.COLUMNS"
                    + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '" + esc(tableName) + "'"
                    + " ORDER BY ORDINAL_POSITION";
        }

        QueryExecutor.Outcome out = queryExecutor.metadata(ds, sql, 15);
        if (!out.success()) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "读取字段清单失败：" + (out.errorMsg() == null ? out.errorCode() : out.errorMsg()));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (List<Object> row : out.rows()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("column", row.get(0));
            m.put("dataType", row.get(1));
            m.put("nullable", "YES".equalsIgnoreCase(String.valueOf(row.get(2))));
            m.put("position", row.get(3));
            items.add(m);
        }
        return ApiResponse.ok(items);
    }

    /** 第一道闸门：库必须存在、启用、且当前用户有授权 */
    private DsDatasource requireGrantedDs(Long userId, Long dsId) {
        DsDatasource ds = dsDatasourceMapper.selectById(dsId);
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + dsId);
        }
        if (ds.getStatus() != DsStatus.ENABLED) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED, "数据源已停用");
        }
        List<SysUserDsGrant> grants = sysUserDsGrantMapper.selectByUserAndDs(userId, dsId);
        boolean allowed = grants != null && grants.stream().anyMatch(g ->
                Boolean.TRUE.equals(g.getCanQuery()) || Boolean.TRUE.equals(g.getCanSubmit()));
        if (!allowed) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED, "你对这个数据源没有访问权限");
        }
        return ds;
    }

    /** 元数据 SQL 里的字符串字面量转义（表名来自路径参数，必须转义单引号） */
    private static String esc(String s) {
        return s == null ? "" : s.replace("'", "''");
    }

    /** 单个数据源的授权聚合 */
    private static final class GrantAgg {
        private boolean canQuery;
        private boolean canSubmit;
        private final List<String> tables = new ArrayList<>();
    }
}
