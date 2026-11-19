package cn.infocenter.admin;

import cn.infocenter.admin.dto.AdminDtos.AdminUserItem;
import cn.infocenter.admin.dto.AdminDtos.DatasourceItem;
import cn.infocenter.admin.dto.AdminDtos.DsAuditorItem;
import cn.infocenter.admin.dto.AdminDtos.GrantItem;
import cn.infocenter.admin.dto.AdminDtos.RoleItem;
import cn.infocenter.admin.dto.AdminRequests.AuditorUpsertItem;
import cn.infocenter.admin.dto.AdminRequests.CreateUserRequest;
import cn.infocenter.admin.dto.AdminRequests.GrantUpsertItem;
import cn.infocenter.admin.dto.AdminRequests.UpdateAuditorsRequest;
import cn.infocenter.admin.dto.AdminRequests.UpdateGrantsRequest;
import cn.infocenter.admin.dto.AdminRequests.UpdateRolesRequest;
import cn.infocenter.admin.dto.AdminRequests.UpdateStatusRequest;
import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsAuditor;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SysRole;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.entity.SysUserDsGrant;
import cn.infocenter.domain.entity.SysUserRole;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.AuditorKind;
import cn.infocenter.domain.enums.GrantSource;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.domain.enums.UserStatus;
import cn.infocenter.mapper.DsAuditorMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SysRoleMapper;
import cn.infocenter.mapper.SysUserDsGrantMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.mapper.SysUserRoleMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.security.RolePerms;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理台接口（契约见 `server/api/05-admin.md`）。
 *
 * <p>本类覆盖 S6 的核心配置闭环：<b>用户与角色 · 数据源授权 · 审核人候选池</b>。
 * 这些都是纯配置读写，不涉及 SQL 判定与真实库连接，因此可以独立于工单域先行落地。
 *
 * <p><b>共享表红线</b>：{@code sys_user} 与源系统（OA / kpi-360）共用。
 * <ul>
 *   <li>登录、口令、建档只动本系统需要的列（username / nickname / deptname / phone / status / deleted）；</li>
 *   <li>任何权限变更一律写 {@code audit_change_log}（append-only）；</li>
 *   <li>禁用走 {@code status=0}，启用回到 {@code status=1}；{@code LEFT} 由源系统维护，接口不允许设置。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 单次批量授权上限（契约 §4.2） */
    private static final int MAX_GRANT_BATCH = 100;

    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 200;

    /** 角色 code → 中文名（与 RolePerms 保持一致，避免另立真相） */
    private static final Map<String, String> ROLE_NAME = Map.of(
            RolePerms.ROLE_USER, "普通用户",
            RolePerms.ROLE_AUDITOR, "审核人",
            RolePerms.ROLE_ADMIN, "管理员");

    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysRoleMapper sysRoleMapper;
    private final SysUserDsGrantMapper grantMapper;
    private final DsDatasourceMapper dsMapper;
    private final DsAuditorMapper auditorMapper;
    private final AuditService auditService;

    public AdminController(SysUserMapper sysUserMapper,
                           SysUserRoleMapper sysUserRoleMapper,
                           SysRoleMapper sysRoleMapper,
                           SysUserDsGrantMapper grantMapper,
                           DsDatasourceMapper dsMapper,
                           DsAuditorMapper auditorMapper,
                           AuditService auditService) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.grantMapper = grantMapper;
        this.dsMapper = dsMapper;
        this.auditorMapper = auditorMapper;
        this.auditService = auditService;
    }

    // ==================================================================
    // §2 用户与角色
    // ==================================================================

    /**
     * 用户列表（分页）。
     *
     * <p>手机号掩码返回（PII）；角色与授权数按需聚合。
     */
    @GetMapping("/users")
    @RequiresPerm(ClientPerms.USERMGR)
    public ApiResponse<PageResult<AdminUserItem>> listUsers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String deptName,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long roleId,
            @RequestParam(required = false) Boolean hasRole,
            @RequestParam(required = false) Boolean hasGrant,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);

        long total = sysUserMapper.countPage(keyword, deptName, status, roleId, hasRole, hasGrant);
        if (total == 0) {
            return ApiResponse.ok(PageResult.empty(p, s));
        }
        List<SysUser> rows = sysUserMapper.selectPage(
                keyword, deptName, status, roleId, hasRole, hasGrant, (p - 1) * s, s);
        return ApiResponse.ok(PageResult.of(toUserItems(rows), total, p, s));
    }

    /**
     * 管理员预建档（§2.0）——唯一建档入口。
     *
     * <p>本项目 {@code auto-create-user=false}，未建档登录名一律拒登，
     * 因此这里是新增登录人员的唯一通道。
     */
    @PostMapping("/users")
    @RequiresPerm(ClientPerms.USERMGR)
    @Transactional
    public ApiResponse<AdminUserItem> createUser(@Valid @RequestBody CreateUserRequest req) {
        String username = req.username().trim();
        if (sysUserMapper.selectByUsername(username) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "登录名已存在：" + username);
        }
        List<Long> roleIds = resolveRoleIds(req.roleCodes());

        SysUser fresh = SysUser.builder()
                .username(username)
                .wecomUserid(isBlank(req.wecomUserid()) ? username : req.wecomUserid().trim())
                .name(req.name().trim())
                .deptName(req.deptName())
                .mobile(req.mobile())
                .status(UserStatus.ACTIVE)
                .build();
        sysUserMapper.insert(fresh);

        Long operatorId = CurrentUserHolder.require().userId();
        for (Long roleId : roleIds) {
            sysUserRoleMapper.insert(SysUserRole.builder()
                    .userId(fresh.getId())
                    .roleId(roleId)
                    .source(GrantSource.MANUAL)
                    .createdBy(operatorId)
                    .build());
        }

        recordAudit(AuditCategory.PERMISSION, AuditAction.GRANT, AuditBizType.USER,
                fresh.getId(), username, req.reason(),
                roleIds.isEmpty() ? null : "roleCodes=" + req.roleCodes());

        return ApiResponse.ok(toUserItems(List.of(sysUserMapper.selectById(fresh.getId()))).get(0));
    }

    /**
     * 调整用户角色（§2.2）：全量替换式（多退少补）。
     *
     * <p>角色在令牌 claim 中缓存，调整后<b>下次静默续期</b>（≤30 分钟）生效；
     * 需即时生效请走「禁用账号」通道（无会话表，不提供强制重签接口）。
     */
    @PostMapping("/users/{userId}/roles")
    @RequiresPerm(ClientPerms.USERMGR)
    @Transactional
    public ApiResponse<Map<String, Object>> updateRoles(@PathVariable Long userId,
                                                        @Valid @RequestBody UpdateRolesRequest req) {
        SysUser user = requireUser(userId);
        Set<Long> targetIds = new LinkedHashSet<>(resolveRoleIds(req.roleCodes()));

        List<SysUserRole> existing = sysUserRoleMapper.selectByUserId(userId);
        Set<Long> currentIds = existing == null ? Set.of()
                : existing.stream().map(SysUserRole::getRoleId).collect(Collectors.toSet());

        Long operatorId = CurrentUserHolder.require().userId();
        // 新增
        for (Long roleId : targetIds) {
            if (!currentIds.contains(roleId)) {
                sysUserRoleMapper.insert(SysUserRole.builder()
                        .userId(userId).roleId(roleId).source(GrantSource.MANUAL).createdBy(operatorId).build());
            }
        }
        // 收回
        for (Long roleId : currentIds) {
            if (!targetIds.contains(roleId)) {
                sysUserRoleMapper.deleteByUserAndRole(userId, roleId);
            }
        }

        boolean granted = targetIds.stream().anyMatch(id -> !currentIds.contains(id));
        boolean revoked = currentIds.stream().anyMatch(id -> !targetIds.contains(id));
        String action = revoked ? AuditAction.REVOKE_PERMISSION : AuditAction.GRANT;
        recordAudit(AuditCategory.PERMISSION, action, AuditBizType.USER, userId, user.getUsername(),
                req.reason(), "roleCodes=" + req.roleCodes() + " granted=" + granted + " revoked=" + revoked);

        return ApiResponse.ok(Map.of("roleCodes", req.roleCodes()));
    }

    /**
     * 启用 / 禁用账号（§2.3）。禁用<b>即时生效</b>（JwtAuthFilter 每次请求查 status）。
     */
    @PostMapping("/users/{userId}/status")
    @RequiresPerm(ClientPerms.USERMGR)
    @Transactional
    public ApiResponse<Map<String, Object>> updateStatus(@PathVariable Long userId,
                                                         @Valid @RequestBody UpdateStatusRequest req) {
        SysUser user = requireUser(userId);
        UserStatus target = switch (req.status().toUpperCase()) {
            case "ACTIVE" -> UserStatus.ACTIVE;
            case "DISABLED" -> UserStatus.DISABLED;
            // LEFT 由源系统（企微同步）维护，接口不允许设置
            case "LEFT" -> throw new BizException(ErrorCode.INVALID_PARAM,
                    "「已离职」由源系统同步维护，接口不允许直接设置");
            default -> throw new BizException(ErrorCode.INVALID_PARAM, "未知状态：" + req.status());
        };
        if (user.getStatus() == target) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "账号已处于该状态");
        }
        sysUserMapper.updateStatus(userId, target);

        // 枚举缺口：LOGIN 组无「状态变更」action，沿用 PERMISSION + ROLE_UPDATE 承载（契约 §2.3 声明）
        recordAudit(AuditCategory.PERMISSION, AuditAction.ROLE_UPDATE, AuditBizType.USER, userId,
                user.getUsername(), "账号状态 " + user.getStatus() + " → " + target + "：" + req.reason(),
                null);

        return ApiResponse.ok(Map.of("status", target.name()));
    }

    /**
     * 角色清单（§2.4）。
     *
     * <p>每个角色附带其功能权限点，前端「角色权限」页直接渲染，无需另立接口。
     */
    @GetMapping("/roles")
    @RequiresPerm(ClientPerms.ROLE)
    public ApiResponse<List<RoleItem>> listRoles() {
        List<SysRole> roles = sysRoleMapper.selectAll();
        List<RoleItem> result = new ArrayList<>();
        if (roles != null) {
            for (SysRole r : roles) {
                result.add(new RoleItem(
                        r.getId(), r.getRoleCode(), r.getRoleName(),
                        r.getRoleType() == null ? null : r.getRoleType().name(),
                        Boolean.TRUE.equals(r.getIsLocked()),
                        r.getDescription(),
                        List.copyOf(RolePerms.permsOf(List.of(r.getRoleCode())))));
            }
        }
        return ApiResponse.ok(result);
    }

    // ==================================================================
    // §4 用户数据源授权
    // ==================================================================

    /**
     * 数据源清单（管理视角，§3.1 只读部分）。
     *
     * <p>与 {@code GET /datasources} 的区别：那个是「我能用哪些」，这个是「平台纳管了哪些」，
     * 管理员做授权矩阵与审核人配置时必须看到全量，包括自己未被授权的库。
     *
     * <p>不返回任何凭证字段；软删除的行不出现。
     */
    @GetMapping("/datasources")
    @RequiresPerm(ClientPerms.GRANT)
    public ApiResponse<List<DatasourceItem>> listDatasources() {
        List<DsDatasource> list = dsMapper.selectAll();
        List<DatasourceItem> result = new ArrayList<>();
        if (list != null) {
            for (DsDatasource d : list) {
                if (d.getDeletedAt() != null) {
                    continue;
                }
                result.add(new DatasourceItem(
                        d.getId(), d.getDsCode(), d.getDsName(),
                        d.getDbType() == null ? null : d.getDbType().name(),
                        d.getHost(), d.getPort(), d.getDbName(),
                        d.getTier() == null ? null : d.getTier().name(),
                        d.getStatus() == null ? null : d.getStatus().name(),
                        d.getExportRowThreshold(),
                        Boolean.TRUE.equals(d.getIsStmtWhitelistEnabled()),
                        d.getRemark()));
            }
        }
        return ApiResponse.ok(result);
    }

    /**
     * 授权清单（分页，§4.1）。
     */
    @GetMapping("/grants")
    @RequiresPerm(ClientPerms.GRANT)
    public ApiResponse<PageResult<GrantItem>> listGrants(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Long dsId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);

        long total = grantMapper.countPage(userId, dsId);
        if (total == 0) {
            return ApiResponse.ok(PageResult.empty(p, s));
        }
        List<SysUserDsGrant> rows = grantMapper.selectPage(userId, dsId, (p - 1) * s, s);

        // 批量取姓名 / 库名，避免 N+1
        Set<Long> uids = rows.stream().map(SysUserDsGrant::getUserId).collect(Collectors.toSet());
        Set<Long> dids = rows.stream().map(SysUserDsGrant::getDsId).collect(Collectors.toSet());
        Map<Long, SysUser> users = uidMap(uids);
        Map<Long, DsDatasource> dss = dsMap(dids);
        Map<Long, SysUser> grantors = uidMap(rows.stream()
                .map(SysUserDsGrant::getGrantedBy).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet()));

        List<GrantItem> items = new ArrayList<>();
        for (SysUserDsGrant g : rows) {
            SysUser u = users.get(g.getUserId());
            DsDatasource d = dss.get(g.getDsId());
            SysUser grantor = g.getGrantedBy() == null ? null : grantors.get(g.getGrantedBy());
            items.add(new GrantItem(
                    g.getId(),
                    g.getUserId(), u == null ? null : u.getName(), u == null ? null : u.getDeptName(),
                    g.getDsId(), d == null ? null : d.getDsName(), d == null ? null : d.getDsCode(),
                    g.getTableName(),
                    Boolean.TRUE.equals(g.getCanQuery()),
                    Boolean.TRUE.equals(g.getCanSubmit()),
                    grantor == null ? null : grantor.getName(),
                    g.getGrantedAt() == null ? null : g.getGrantedAt().format(TS),
                    g.getUpdatedAt() == null ? null : g.getUpdatedAt().format(TS)));
        }
        return ApiResponse.ok(PageResult.of(items, total, p, s));
    }

    /**
     * 批量设置授权（§4.2，幂等 upsert）。
     *
     * <p><b>联动规则由服务端强制</b>，不信任客户端传值：
     * <ol>
     *   <li>{@code canSubmit=1} → 自动置 {@code canQuery=1}（能提单必然能查）；</li>
     *   <li>{@code canQuery=0} → 自动置 {@code canSubmit=0}（关查询联动关提单）；</li>
     *   <li>两者都 false 等价于「收回授权」，行保留供审计追溯（不物理删除）。</li>
     * </ol>
     */
    @PutMapping("/grants")
    @RequiresPerm(ClientPerms.GRANT)
    @Transactional
    public ApiResponse<Map<String, Object>> updateGrants(@Valid @RequestBody UpdateGrantsRequest req) {
        if (req.items().size() > MAX_GRANT_BATCH) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "单次最多 " + MAX_GRANT_BATCH + " 条，当前 " + req.items().size());
        }
        Long operatorId = CurrentUserHolder.require().userId();
        int updated = 0;

        for (GrantUpsertItem item : req.items()) {
            String table = isBlank(item.tableName()) ? "*" : item.tableName().trim();

            // 服务端强制联动（不与客户端传来的组合做协商）
            boolean canQuery = Boolean.TRUE.equals(item.canQuery());
            boolean canSubmit = Boolean.TRUE.equals(item.canSubmit());
            if (canSubmit) {
                canQuery = true;
            }
            if (!canQuery) {
                canSubmit = false;
            }

            if (sysUserMapper.selectById(item.userId()) == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "用户不存在：" + item.userId());
            }
            if (dsMapper.selectById(item.dsId()) == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + item.dsId());
            }

            SysUserDsGrant existing = grantMapper.selectByUserDsTable(item.userId(), item.dsId(), table);
            boolean fromQuery = existing != null && Boolean.TRUE.equals(existing.getCanQuery());
            boolean fromSubmit = existing != null && Boolean.TRUE.equals(existing.getCanSubmit());

            if (existing == null) {
                SysUserDsGrant fresh = SysUserDsGrant.builder()
                        .userId(item.userId()).dsId(item.dsId()).tableName(table)
                        .canQuery(canQuery).canSubmit(canSubmit).grantedBy(operatorId)
                        .build();
                grantMapper.insert(fresh);
            } else {
                // 走 Mapper 里的联动 SQL（再兜一层，防止绕过本方法直接写库）
                SysUserDsGrant patch = SysUserDsGrant.builder()
                        .id(existing.getId()).canQuery(canQuery).canSubmit(canSubmit).build();
                grantMapper.update(patch);
            }
            updated++;

            // 能力从无到有 = GRANT；从有到无 = REVOKE；仅调整组合记 GRANT（调整）
            boolean nowAny = canQuery || canSubmit;
            boolean beforeAny = fromQuery || fromSubmit;
            String action = (!nowAny && beforeAny) ? AuditAction.REVOKE_PERMISSION : AuditAction.GRANT;
            recordAudit(AuditCategory.GRANT, action, AuditBizType.GRANT,
                    existing == null ? null : existing.getId(),
                    "user=" + item.userId() + " ds=" + item.dsId() + " table=" + table,
                    req.reason(),
                    "canQuery=" + fromQuery + "→" + canQuery + ", canSubmit=" + fromSubmit + "→" + canSubmit);
        }
        return ApiResponse.ok(Map.of("updated", updated));
    }

    // ==================================================================
    // §5 审核人候选池
    // ==================================================================

    /**
     * 查看候选池（§5.1），含已停用项（停用不删，供审计追溯）。
     */
    @GetMapping("/datasources/{dsId}/auditors")
    @RequiresPerm(ClientPerms.AUDITOR)
    public ApiResponse<List<DsAuditorItem>> listAuditors(@PathVariable Long dsId) {
        requireDs(dsId);
        List<DsAuditor> rows = auditorMapper.selectByDsId(dsId);
        if (rows == null || rows.isEmpty()) {
            return ApiResponse.ok(List.of());
        }
        Map<Long, SysUser> users = uidMap(rows.stream()
                .map(DsAuditor::getUserId).collect(Collectors.toSet()));

        List<DsAuditorItem> items = new ArrayList<>();
        for (DsAuditor a : rows) {
            SysUser u = users.get(a.getUserId());
            items.add(new DsAuditorItem(
                    a.getId(), a.getDsId(), a.getUserId(),
                    u == null ? null : u.getName(),
                    u == null ? null : u.getDeptName(),
                    a.getAuditorKind() == null ? null : a.getAuditorKind().name(),
                    Boolean.TRUE.equals(a.getIsActive())));
        }
        return ApiResponse.ok(items);
    }

    /**
     * 调整候选池（§5.2）：全量替换式，未在列表中的项置 {@code is_active=0}（不物理删除）。
     */
    @PutMapping("/datasources/{dsId}/auditors")
    @RequiresPerm(ClientPerms.AUDITOR)
    @Transactional
    public ApiResponse<Map<String, Object>> updateAuditors(@PathVariable Long dsId,
                                                           @Valid @RequestBody UpdateAuditorsRequest req) {
        requireDs(dsId);
        Long operatorId = CurrentUserHolder.require().userId();

        Map<Long, AuditorKind> target = new HashMap<>();
        for (AuditorUpsertItem it : req.items()) {
            AuditorKind kind;
            try {
                kind = AuditorKind.valueOf(it.auditorKind().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new BizException(ErrorCode.INVALID_PARAM, "未知 auditorKind：" + it.auditorKind());
            }
            if (sysUserMapper.selectById(it.userId()) == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "用户不存在：" + it.userId());
            }
            target.put(it.userId(), kind);
        }

        List<DsAuditor> existing = auditorMapper.selectByDsId(dsId);
        Map<Long, DsAuditor> byUser = existing == null ? Map.of()
                : existing.stream().collect(Collectors.toMap(DsAuditor::getUserId, Function.identity(), (x, y) -> x));

        int changed = 0;
        // 新增 / 更新
        for (Map.Entry<Long, AuditorKind> e : target.entrySet()) {
            DsAuditor row = byUser.get(e.getKey());
            boolean active = req.items().stream()
                    .filter(it -> it.userId().equals(e.getKey()))
                    .map(it -> !Boolean.FALSE.equals(it.isActive()))
                    .findFirst().orElse(true);

            if (row == null) {
                auditorMapper.insert(DsAuditor.builder()
                        .dsId(dsId).userId(e.getKey()).auditorKind(e.getValue())
                        .isActive(active).createdBy(operatorId).build());
                changed++;
            } else if (row.getAuditorKind() != e.getValue() || Boolean.TRUE.equals(row.getIsActive()) != active) {
                row.setAuditorKind(e.getValue());
                row.setIsActive(active);
                auditorMapper.update(row);
                changed++;
            }
        }
        // 移除（置停用，不删行）
        for (DsAuditor row : byUser.values()) {
            if (!target.containsKey(row.getUserId()) && Boolean.TRUE.equals(row.getIsActive())) {
                row.setIsActive(false);
                auditorMapper.update(row);
                changed++;
            }
        }

        recordAudit(AuditCategory.AUDITOR, AuditAction.UPDATE_POLICY, AuditBizType.AUDITOR, dsId,
                "ds=" + dsId, req.reason(), "candidates=" + target.size() + " changed=" + changed);

        return ApiResponse.ok(Map.of("changed", changed));
    }

    // ==================================================================
    // 内部
    // ==================================================================

    private SysUser requireUser(Long userId) {
        SysUser u = sysUserMapper.selectById(userId);
        if (u == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        return u;
    }

    private void requireDs(Long dsId) {
        if (dsMapper.selectById(dsId) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在");
        }
    }

    /** 角色 code → roleId；未知 code 直接 42201 */
    private List<Long> resolveRoleIds(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        for (String code : codes) {
            SysRole role = sysRoleMapper.selectByCode(code);
            if (role == null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "未知角色码：" + code);
            }
            ids.add(role.getId());
        }
        return ids;
    }

    private Map<Long, SysUser> uidMap(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<SysUser> list = sysUserMapper.selectByIds(new ArrayList<>(ids));
        return list == null ? Map.of()
                : list.stream().collect(Collectors.toMap(SysUser::getId, Function.identity(), (x, y) -> x));
    }

    private Map<Long, DsDatasource> dsMap(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<DsDatasource> list = dsMapper.selectByIds(new ArrayList<>(ids));
        return list == null ? Map.of()
                : list.stream().collect(Collectors.toMap(DsDatasource::getId, Function.identity(), (x, y) -> x));
    }

    /** 实体 → 列表项（批量填充角色与授权数，避免 N+1） */
    private List<AdminUserItem> toUserItems(List<SysUser> users) {
        if (users == null || users.isEmpty()) {
            return List.of();
        }
        List<AdminUserItem> items = new ArrayList<>(users.size());
        for (SysUser u : users) {
            List<SysRole> roles = sysUserRoleMapper.selectRolesByUserId(u.getId());
            // 角色按权限高低排（管理员 > 审核人 > 普通用户），而不是按授权先后。
            //
            // 数据层是 `ORDER BY ur.id`，即「先授了哪个角色就先显示哪个」——
            // 一个先给了 USER、后升级成 ADMIN 的人，界面上会显示成「USER、ADMIN」，
            // 看起来像权限很低。展示顺序必须反映实际权限级别。
            List<String> codes = roles == null ? List.of()
                    : roles.stream().map(SysRole::getRoleCode)
                            .sorted(Comparator.comparingInt(AdminController::roleRank))
                            .toList();
            String roleTxt = codes.isEmpty() ? "未分配角色"
                    : codes.stream().map(c -> ROLE_NAME.getOrDefault(c, c))
                            .collect(Collectors.joining("、"));
            // 授权数只算「有效」的行（can_query 或 can_submit 为真）。
            //
            // 收回授权时是把两项都置 0 但保留行（供审计追溯），所以直接 size()
            // 会把已收回的人算成"有 N 个库"—— 这与「未授权」筛选项自相矛盾：
            // admin 明明列在「未授权」结果里，旁边却写着"授权 1"。
            int grantCount = 0;
            List<SysUserDsGrant> grants = grantMapper.selectByUserId(u.getId());
            if (grants != null) {
                for (SysUserDsGrant g : grants) {
                    if (Boolean.TRUE.equals(g.getCanQuery()) || Boolean.TRUE.equals(g.getCanSubmit())) {
                        grantCount++;
                    }
                }
            }

            items.add(new AdminUserItem(
                    u.getId(), u.getUsername(), u.getWecomUserid(), u.getName(), u.getDeptName(),
                    maskMobile(u.getMobile()),
                    u.getStatus() == null ? null : u.getStatus().name(),
                    codes, roleTxt,
                    // 旧表无 last_login_at 列，登录时间以审计表为准
                    null,
                    grantCount));
        }
        // 排序必须与 SQL 的 ORDER BY 保持一致（有角色的在前、再按 id）。
        //
        // 这里原来只把 ADMIN 提到前面、其余按 userId 重排 —— 那会把 SQL 已经分好的
        // 「有角色 / 无角色」顺序整个打乱：第 1 页查回来的是有角色的人，
        // 重排后却按 id 穿插进无角色用户，看起来像 SQL 排序没生效。
        // 保持幂等（对已排序结果再排一次不变），也顺手覆盖其它调用方。
        items.sort(Comparator
                .comparingInt((AdminUserItem i) -> i.roleCodes().isEmpty() ? 1 : 0)
                .thenComparing(AdminUserItem::userId));
        return items;
    }

    /**
     * 角色排序权重：管理员 &gt; 审核人 &gt; 普通用户 &gt; 未知角色。
     *
     * <p>用于列表里一人多角色时的展示顺序。数字越小越靠前；
     * 未登记的角色统一排最后（保持稳定，不做字母序，否则自定义角色会插到中间）。
     */
    private static int roleRank(String roleCode) {
        if (RolePerms.ROLE_ADMIN.equals(roleCode)) {
            return 0;
        }
        if (RolePerms.ROLE_AUDITOR.equals(roleCode)) {
            return 1;
        }
        if (RolePerms.ROLE_USER.equals(roleCode)) {
            return 2;
        }
        return 9;
    }

    /**
     * 手机号掩码（PII）：保留前 3 后 4，中间固定 4 个星号。
     *
     * <p>不用「按长度算星号个数」，因为那会泄露原号码位数。
     */
    private static String maskMobile(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return null;
        }
        String m = mobile.trim();
        if (m.length() <= 7) {
            return "****";
        }
        return m.substring(0, 3) + "****" + m.substring(m.length() - 4);
    }

    /** 写一条管理动作审计（操作人取自当前令牌） */
    private void recordAudit(AuditCategory category, String action, AuditBizType bizType,
                             Long bizId, String bizNo, String detail, String extra) {
        LoginUser me = CurrentUserHolder.require();
        auditService.record(category, action, bizType, bizId, bizNo,
                me.userId(), me.name(), me.deptName(),
                operatorRoleOf(me), detail, null, me.clientVersion());
    }

    /** 与 AuditService 内部一致的角色推导（避免重复实现两份口径） */
    private static OperatorRole operatorRoleOf(LoginUser user) {
        List<String> roles = user.roles();
        if (roles == null || roles.isEmpty()) {
            return OperatorRole.USER;
        }
        if (roles.contains(RolePerms.ROLE_ADMIN)) {
            return OperatorRole.ADMIN;
        }
        if (roles.contains(RolePerms.ROLE_AUDITOR)) {
            return OperatorRole.AUDITOR;
        }
        return OperatorRole.USER;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
