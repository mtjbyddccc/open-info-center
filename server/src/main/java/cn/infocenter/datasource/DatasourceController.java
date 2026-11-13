package cn.infocenter.datasource;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SysUserDsGrant;
import cn.infocenter.domain.enums.DsStatus;
import cn.infocenter.datasource.dto.DataSourceView;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SysUserDsGrantMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import org.springframework.web.bind.annotation.GetMapping;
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

    public DatasourceController(DsDatasourceMapper dsDatasourceMapper,
                                SysUserDsGrantMapper sysUserDsGrantMapper) {
        this.dsDatasourceMapper = dsDatasourceMapper;
        this.sysUserDsGrantMapper = sysUserDsGrantMapper;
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

    /** 单个数据源的授权聚合 */
    private static final class GrantAgg {
        private boolean canQuery;
        private boolean canSubmit;
        private final List<String> tables = new ArrayList<>();
    }
}
