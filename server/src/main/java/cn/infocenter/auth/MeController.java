package cn.infocenter.auth;

import cn.infocenter.auth.dto.UserProfile;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SysUserDsGrant;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SysUserDsGrantMapper;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 当前用户档案接口。
 *
 * <p>客户端在登录后调用一次，用于拉取角色、权限点与最低版本要求；
 * 之后权限变更可通过再次调用 {@code /me} 感知。
 */
@RestController
@RequestMapping("/api/v1")
public class MeController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AuthService authService;
    private final SysUserDsGrantMapper grantMapper;
    private final DsDatasourceMapper dsMapper;

    public MeController(AuthService authService,
                        SysUserDsGrantMapper grantMapper,
                        DsDatasourceMapper dsMapper) {
        this.authService = authService;
        this.grantMapper = grantMapper;
        this.dsMapper = dsMapper;
    }

    /** 当前登录用户档案 */
    @GetMapping("/me")
    public ApiResponse<UserProfile> me() {
        LoginUser user = CurrentUserHolder.require();
        return ApiResponse.ok(authService.loadProfile(user.userId()));
    }

    /**
     * 我的数据源权限（{@code sys_user_ds_grant} 的本人视图）。
     *
     * <p><b>只读本人</b>：不接受 {@code userId} 参数，避免横向越权枚举他人授权。
     *
     * <p>返回的是<b>授权行</b>而不是「合并后的最终结论」：一行 = 人 × 库 × 表，
     * {@code tableName='*'} 表示整库。前端要展示「具体表行优先于 * 行」的真实配置，
     * 就不能在服务端提前合并 —— 合并后用户看不到自己哪张表被单独收紧了。
     *
     * <p>{@code effective} 是服务端算好的「该行是否实际可用」（库停用 / 两个能力都为 0 → false），
     * 让前端不必再复刻一遍判定逻辑。
     */
    @GetMapping("/me/grants")
    public ApiResponse<List<Map<String, Object>>> myGrants() {
        LoginUser user = CurrentUserHolder.require();
        List<SysUserDsGrant> rows = grantMapper.selectByUserId(user.userId());
        List<Map<String, Object>> items = new ArrayList<>();
        if (rows == null || rows.isEmpty()) {
            return ApiResponse.ok(items);
        }

        Map<Long, DsDatasource> dss = dsMapper.selectByIds(
                        rows.stream().map(SysUserDsGrant::getDsId).filter(java.util.Objects::nonNull)
                                .distinct().collect(Collectors.toList()))
                .stream().collect(Collectors.toMap(DsDatasource::getId, Function.identity(), (a, b) -> a));

        for (SysUserDsGrant g : rows) {
            DsDatasource ds = dss.get(g.getDsId());
            boolean canQuery = Boolean.TRUE.equals(g.getCanQuery());
            boolean canSubmit = Boolean.TRUE.equals(g.getCanSubmit());
            boolean dsEnabled = ds != null && ds.getStatus() == cn.infocenter.domain.enums.DsStatus.ENABLED;

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("grantId", g.getId());
            m.put("dsId", g.getDsId());
            m.put("dsCode", ds == null ? null : ds.getDsCode());
            m.put("dsName", ds == null ? null : ds.getDsName());
            m.put("dbType", ds == null || ds.getDbType() == null ? null : ds.getDbType().name());
            m.put("tier", ds == null || ds.getTier() == null ? null : ds.getTier().name());
            m.put("dsStatus", ds == null || ds.getStatus() == null ? null : ds.getStatus().name());
            m.put("tableName", g.getTableName());
            m.put("canQuery", canQuery);
            m.put("canSubmit", canSubmit);
            m.put("effective", dsEnabled && (canQuery || canSubmit));
            m.put("grantedAt", g.getGrantedAt() == null ? null : g.getGrantedAt().format(TS));
            m.put("updatedAt", g.getUpdatedAt() == null ? null : g.getUpdatedAt().format(TS));
            items.add(m);
        }
        return ApiResponse.ok(items);
    }
}
