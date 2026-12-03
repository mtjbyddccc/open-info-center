package cn.infocenter.admin;

import cn.infocenter.admin.dto.AdminDtos.AdminUserItem;
import cn.infocenter.admin.dto.AdminDtos.DatasourceItem;
import cn.infocenter.admin.dto.AdminDtos.DsAuditorItem;
import cn.infocenter.admin.dto.AdminDtos.GrantItem;
import cn.infocenter.admin.dto.AdminDtos.RoleItem;
import cn.infocenter.admin.dto.AdminRequests.AuditorUpsertItem;
import cn.infocenter.admin.dto.AdminRequests.CreateRoleRequest;
import cn.infocenter.admin.dto.AdminRequests.CreateUserRequest;
import cn.infocenter.admin.dto.AdminRequests.GrantUpsertItem;
import cn.infocenter.admin.dto.AdminRequests.UpdateAuditorsRequest;
import cn.infocenter.admin.dto.AdminRequests.UpdateGrantsRequest;
import cn.infocenter.admin.dto.AdminRequests.UpdateRoleRequest;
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
import cn.infocenter.domain.enums.RoleType;
import cn.infocenter.domain.enums.UserStatus;
import cn.infocenter.mapper.DsAuditorMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SysRoleMapper;
import cn.infocenter.mapper.SysRolePermissionMapper;
import cn.infocenter.mapper.SysUserDsGrantMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.mapper.SysUserRoleMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.security.RolePermService;
import cn.infocenter.security.RolePerms;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    private final SysRolePermissionMapper rolePermMapper;
    private final RolePermService rolePermService;
    private final SysUserDsGrantMapper grantMapper;
    private final DsDatasourceMapper dsMapper;
    private final DsAuditorMapper auditorMapper;
    private final AuditService auditService;

    public AdminController(SysUserMapper sysUserMapper,
                           SysUserRoleMapper sysUserRoleMapper,
                           SysRoleMapper sysRoleMapper,
                           SysRolePermissionMapper rolePermMapper,
                           RolePermService rolePermService,
                           SysUserDsGrantMapper grantMapper,
                           DsDatasourceMapper dsMapper,
                           DsAuditorMapper auditorMapper,
                           AuditService auditService) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.rolePermMapper = rolePermMapper;
        this.rolePermService = rolePermService;
        this.grantMapper = grantMapper;
        this.dsMapper = dsMapper;
        this.auditorMapper = auditorMapper;
        this.auditService = auditService;
    }

    // ==================================================================
    // §2 用户与角色
    // ==================================================================

    /**
     * 选人搜索（V18）——授权 / 审核人勾选场景的轻量用户搜索。
     *
     * <p>按姓名 / 登录名模糊匹配，只返回在职在用账号，精简字段（无 PII、无角色聚合）。
     * 权限点 {@code grant} 或 {@code usermgr} 任一：授权管理员搜人选人；
     * 单独持 usermgr 的账号走完整用户列表 §2.1。
     *
     * <p>「拼音 / 首字母模糊」由前端在本地做（选人下拉一次拉全量在职人员，见 `core/pinyin.ts`），
     * 后端不引拼音依赖、不存拼音列。
     */
    @GetMapping("/users/search")
    @RequiresPerm({ClientPerms.GRANT, ClientPerms.USERMGR})
    public ApiResponse<List<Map<String, Object>>> searchUsers(
            @RequestParam String keyword,
            @RequestParam(required = false) Integer limit) {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) {
            return ApiResponse.ok(List.of());
        }
        int lim = limit == null || limit < 1 ? 20 : Math.min(limit, 50);
        List<Map<String, Object>> items = new ArrayList<>();
        for (SysUser u : sysUserMapper.searchActive(kw, lim)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", u.getId());
            item.put("username", u.getUsername());
            item.put("name", u.getName());
            item.put("deptName", u.getDeptName());
            items.add(item);
        }
        return ApiResponse.ok(items);
    }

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
     * 权限点<b>以 {@code sys_role_permission} 为准</b>，因此自定义角色的勾选状态也能如实返回。
     */
    @GetMapping("/roles")
    @RequiresPerm(ClientPerms.ROLE)
    public ApiResponse<List<RoleItem>> listRoles() {
        List<SysRole> roles = sysRoleMapper.selectAll();
        Map<String, List<String>> permsByCode = rolePermService.permsByRoleCode();
        List<RoleItem> result = new ArrayList<>();
        if (roles != null) {
            for (SysRole r : roles) {
                result.add(toRoleItem(r, permsByCode.get(r.getRoleCode())));
            }
        }
        return ApiResponse.ok(result);
    }

    /**
     * 新建自定义角色（§2.5）。
     *
     * <p>角色编码是功能权限的契约键，写入前统一转大写并校验格式；
     * 权限点必须落在 {@link ClientPerms#ALL} 词典内 —— 词典仍在代码里，
     * 本接口只负责「角色 → 权限点」的绑定关系。
     */
    @PostMapping("/roles")
    @RequiresPerm(ClientPerms.ROLE)
    @Transactional
    public ApiResponse<RoleItem> createRole(@Valid @RequestBody CreateRoleRequest req) {
        String code = req.roleCode().trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z][A-Z0-9_]{1,31}")) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "角色编码只能是大写字母 / 数字 / 下划线，且以字母开头（2~32 位）");
        }
        if (sysRoleMapper.selectByCode(code) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "角色编码已存在：" + code);
        }
        List<String> perms = validatePerms(req.perms());

        SysRole role = SysRole.builder()
                .roleCode(code)
                .roleName(req.roleName().trim())
                .roleType(RoleType.CUSTOM)
                .isLocked(false)
                .description(trimToNull(req.description()))
                .build();
        sysRoleMapper.insert(role);
        rolePermMapper.insertBatch(role.getId(), perms, CurrentUserHolder.require().userId());

        recordAudit(AuditCategory.PERMISSION, AuditAction.ROLE_UPDATE, AuditBizType.ROLE,
                role.getId(), code, "新建角色：" + req.reason(), "perms=" + perms);

        return ApiResponse.ok(toRoleItem(role, perms));
    }

    /**
     * 修改自定义角色（§2.5）：显示名 / 说明 / 权限点（全量替换）。
     *
     * <p><b>系统角色不允许改</b>：内置角色的权限点是系统行为的基线，
     * 改坏了会让管理员自己也进不去管理台；需要不同权限组合请新建自定义角色。
     */
    @PutMapping("/roles/{roleId}")
    @RequiresPerm(ClientPerms.ROLE)
    @Transactional
    public ApiResponse<RoleItem> updateRole(@PathVariable Long roleId,
                                            @Valid @RequestBody UpdateRoleRequest req) {
        SysRole role = requireRole(roleId);
        if (Boolean.TRUE.equals(role.getIsLocked())) {
            throw new BizException(ErrorCode.ROLE_DENIED,
                    "系统角色（" + role.getRoleName() + "）的权限点固定，不可修改；如需调整请新建自定义角色");
        }
        List<String> before = rolePermMapper.selectPermCodesByRoleId(roleId);
        List<String> perms = validatePerms(req.perms());

        sysRoleMapper.update(SysRole.builder()
                .id(roleId)
                .roleName(req.roleName().trim())
                .description(req.description() == null ? "" : req.description().trim())
                .build());
        rolePermMapper.deleteByRoleId(roleId);
        rolePermMapper.insertBatch(roleId, perms, CurrentUserHolder.require().userId());

        role.setRoleName(req.roleName().trim());
        role.setDescription(trimToNull(req.description()));
        recordAudit(AuditCategory.PERMISSION, AuditAction.ROLE_UPDATE, AuditBizType.ROLE,
                roleId, role.getRoleCode(), "修改角色：" + req.reason(),
                "perms " + before + " → " + perms);

        return ApiResponse.ok(toRoleItem(role, perms));
    }

    /**
     * 删除自定义角色（§2.5）。
     *
     * <p>两条硬约束：系统角色不可删；<b>还有人持有该角色时不可删</b> ——
     * 否则那些人的权限会静默消失。需先在人身上把角色改掉，再来删。
     */
    @DeleteMapping("/roles/{roleId}")
    @RequiresPerm(ClientPerms.ROLE)
    @Transactional
    public ApiResponse<Map<String, Object>> deleteRole(@PathVariable Long roleId,
                                                       @RequestParam(required = false) String reason) {
        SysRole role = requireRole(roleId);
        if (Boolean.TRUE.equals(role.getIsLocked())) {
            throw new BizException(ErrorCode.ROLE_DENIED, "系统角色不可删除");
        }
        long holders = sysUserRoleMapper.countByRoleId(roleId);
        if (holders > 0) {
            throw new BizException(ErrorCode.STATE_CONFLICT,
                    "该角色仍被 " + holders + " 人使用，请先到「用户与角色」把这些人改成其它角色后再删除");
        }
        List<String> before = rolePermMapper.selectPermCodesByRoleId(roleId);
        rolePermMapper.deleteByRoleId(roleId);
        int deleted = sysRoleMapper.deleteById(roleId);

        recordAudit(AuditCategory.PERMISSION, AuditAction.DELETE, AuditBizType.ROLE,
                roleId, role.getRoleCode(),
                "删除角色：" + (isBlank(reason) ? "未填写原因" : reason), "perms=" + before);

        return ApiResponse.ok(Map.of("deleted", deleted > 0));
    }

    /** 把角色实体 + 权限点拼成出参 */
    private static RoleItem toRoleItem(SysRole r, List<String> perms) {
        return new RoleItem(
                r.getId(), r.getRoleCode(), r.getRoleName(),
                r.getRoleType() == null ? null : r.getRoleType().name(),
                Boolean.TRUE.equals(r.getIsLocked()),
                r.getDescription(),
                perms == null ? List.of() : List.copyOf(perms));
    }

    /** 权限点词典校验（未知短码 → 42201） */
    private List<String> validatePerms(List<String> perms) {
        try {
            return rolePermService.validate(perms);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.INVALID_PARAM, e.getMessage());
        }
    }

    private SysRole requireRole(Long roleId) {
        SysRole role = sysRoleMapper.selectById(roleId);
        if (role == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "角色不存在");
        }
        return role;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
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
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();

        long total = grantMapper.countPage(userId, dsId, kw);
        if (total == 0) {
            return ApiResponse.ok(PageResult.empty(p, s));
        }
        List<SysUserDsGrant> rows = grantMapper.selectPage(userId, dsId, kw, (p - 1) * s, s);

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
                    d == null || d.getTier() == null ? null : d.getTier().name(),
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
     * 审核人候选人：**在职 + 已分配角色**的人（一条 SQL 出全量，一次请求）。
     *
     * <p><b>为什么单开这个接口</b>：选人下拉原来走 {@code GET /users} 分页拉全量
     * —— 在职 1500+ 人就是 8 个请求，而且每页 200 人还要逐人查角色与授权（N+1 极重），
     * 前端还要自己再筛一遍「有角色」。而审核人只需要「有角色的人」：
     * 没角色 = 没有任何权限点，加进审核池也履职不了。这里直接返回候选，前端一次拿完。
     *
     * <p>返回结构与 {@code GET /users} 的列表项一致，前端可复用同一个类型
     * （授权数固定 0 —— 选人不需要）。
     */
    @GetMapping("/auditor-candidates")
    @RequiresPerm(ClientPerms.AUDITOR)
    public ApiResponse<List<AdminUserItem>> auditorCandidates() {
        List<Map<String, Object>> rows = sysUserRoleMapper.selectActiveUsersWithRoles();
        // 一人多角色 → 多行，按 userId 聚合
        Map<Long, CandidateAcc> acc = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Object rawId = r.get("userId");
            if (!(rawId instanceof Number n)) {
                continue;
            }
            long uid = n.longValue();
            CandidateAcc a = acc.computeIfAbsent(uid, k -> new CandidateAcc(
                    uid,
                    (String) r.get("username"),
                    (String) r.get("name"),
                    (String) r.get("deptName")));
            String code = (String) r.get("roleCode");
            if (code != null) {
                String name = (String) r.get("roleName");
                a.roles.add(new String[]{code, name == null || name.isBlank()
                        ? ROLE_NAME.getOrDefault(code, code) : name});
            }
        }

        List<AdminUserItem> items = new ArrayList<>(acc.size());
        for (CandidateAcc a : acc.values()) {
            // 排序规则与 /users 一致：管理员 > 审核人 > 普通用户 > 自定义角色
            List<String[]> sorted = a.roles.stream()
                    .sorted(Comparator.comparingInt(x -> roleRank(x[0])))
                    .toList();
            List<String> codes = sorted.stream().map(x -> x[0]).toList();
            String roleTxt = sorted.stream().map(x -> x[1]).collect(Collectors.joining("、"));
            items.add(new AdminUserItem(
                    a.userId, a.username, null, a.name, a.deptName,
                    null, "ACTIVE", codes, roleTxt, null, 0));
        }
        // 有管理角色的排前面，再按 userId —— 与列表页同口径
        items.sort(Comparator
                .comparingInt((AdminUserItem u) -> u.roleCodes().isEmpty() ? 9 : roleRank(u.roleCodes().get(0)))
                .thenComparing(AdminUserItem::userId));
        return ApiResponse.ok(items);
    }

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
        boolean platform = dsId != null && dsId == 0L;

        /*
         * 去重键：数据源池按 userId（一人一个审核角色，沿用旧语义）；
         * 平台池按 userId + kind（V18：同一人可同时在运维审核池与口径审核池）。
         */
        Map<String, AuditorKind> target = new LinkedHashMap<>();
        Map<String, Boolean> activeOf = new HashMap<>();
        for (AuditorUpsertItem it : req.items()) {
            AuditorKind kind;
            try {
                kind = AuditorKind.valueOf(it.auditorKind().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new BizException(ErrorCode.INVALID_PARAM, "未知 auditorKind：" + it.auditorKind());
            }
            // 平台池只接受 OPSAUDIT / CALIBER；数据源池只接受 AUDITOR / OWNER
            if (platform && kind != AuditorKind.OPSAUDIT && kind != AuditorKind.CALIBER) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "平台级审核池只支持 OPSAUDIT（运维审核）/ CALIBER（口径审核）");
            }
            if (!platform && kind != AuditorKind.AUDITOR && kind != AuditorKind.OWNER) {
                throw new BizException(ErrorCode.INVALID_PARAM,
                        "数据源审核池只支持 AUDITOR（审核人）/ OWNER（责任人）");
            }
            if (sysUserMapper.selectById(it.userId()) == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "用户不存在：" + it.userId());
            }
            String key = auditorKey(platform, it.userId(), kind);
            target.put(key, kind);
            activeOf.put(key, !Boolean.FALSE.equals(it.isActive()));
        }

        List<DsAuditor> existing = auditorMapper.selectByDsId(dsId);
        Map<String, DsAuditor> byKey = new HashMap<>();
        if (existing != null) {
            for (DsAuditor row : existing) {
                byKey.put(auditorKey(platform, row.getUserId(), row.getAuditorKind()), row);
            }
        }

        int changed = 0;
        // 新增 / 更新
        for (Map.Entry<String, AuditorKind> e : target.entrySet()) {
            DsAuditor row = byKey.get(e.getKey());
            boolean active = Boolean.TRUE.equals(activeOf.get(e.getKey()));

            if (row == null) {
                Long uid = Long.valueOf(e.getKey().contains("|") ? e.getKey().substring(0, e.getKey().indexOf('|')) : e.getKey());
                auditorMapper.insert(DsAuditor.builder()
                        .dsId(dsId).userId(uid).auditorKind(e.getValue())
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
        for (Map.Entry<String, DsAuditor> e : byKey.entrySet()) {
            DsAuditor row = e.getValue();
            if (!target.containsKey(e.getKey()) && Boolean.TRUE.equals(row.getIsActive())) {
                row.setIsActive(false);
                auditorMapper.update(row);
                changed++;
            }
        }

        recordAudit(AuditCategory.AUDITOR, AuditAction.UPDATE_POLICY, AuditBizType.AUDITOR, dsId,
                "ds=" + dsId, req.reason(), "candidates=" + target.size() + " changed=" + changed);

        return ApiResponse.ok(Map.of("changed", changed));
    }

    /** 审核池去重键：平台池 userId|KIND，数据源池 userId */
    private static String auditorKey(boolean platform, Long userId, AuditorKind kind) {
        return platform ? userId + "|" + (kind == null ? "" : kind.name()) : String.valueOf(userId);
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
        if (dsId == 0L) {
            return; // V16：平台级候选池（运维审核/口径审核），仅审核人配置使用，不是数据源
        }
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
            List<SysRole> sortedRoles = roles == null ? List.of()
                    : roles.stream()
                            .sorted(Comparator.comparingInt(r -> roleRank(r.getRoleCode())))
                            .toList();
            List<String> codes = sortedRoles.stream().map(SysRole::getRoleCode).toList();
            // 显示名优先取库里的 role_name —— 自定义角色在代码里没有中文名，
            // 用常量表兜底会把它显示成裸 code（如 RISK_REVIEWER）。
            String roleTxt = sortedRoles.isEmpty() ? "未分配角色"
                    : sortedRoles.stream().map(AdminController::roleDisplayName)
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
    private static int roleRank(String roleCode) {        if (RolePerms.ROLE_ADMIN.equals(roleCode)) {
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

    /** 审核人候选聚合载体：一人多角色时把多行合并成一条 */
    private static final class CandidateAcc {
        final long userId;
        final String username;
        final String name;
        final String deptName;
        /** 每个元素 = [roleCode, roleName] */
        final List<String[]> roles = new ArrayList<>();

        CandidateAcc(long userId, String username, String name, String deptName) {
            this.userId = userId;
            this.username = username;
            this.name = name;
            this.deptName = deptName;
        }
    }

    /** 角色显示名：库里优先，内置常量兜底 */
    private static String roleDisplayName(SysRole role) {
        String name = role.getRoleName();
        if (name != null && !name.isBlank()) {
            return name;
        }
        return ROLE_NAME.getOrDefault(role.getRoleCode(), role.getRoleCode());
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
