package cn.infocenter.admin;

import cn.infocenter.admin.dto.AdminRequests.SecLevelToggleRequest;
import cn.infocenter.admin.dto.AdminRequests.SecLevelUpsertRequest;
import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SecTableLevel;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.SecurityLevel;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SecTableLevelMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.ticket.assess.SecLevelRule;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 敏感表分级管理（契约见 {@code server/api/05-admin.md}，V12 新增）。
 *
 * <p>清单是表级安全分级的唯一真相，判定链路按 {@code (ds_id, db_name, table_name)}
 * 等值匹配生效行（ds_id 为空 = 台账行，库纳管后回填）。写约束：
 * <ul>
 *   <li>权限点 {@code cfg}（系统参数）—— 与数据源管理、审批矩阵同级；</li>
 *   <li>等级与分项的约束：保存时校验 {@code securityLevel ≥ 三个分项就高}
 *       （允许手动上调、不允许下调，等级与依据不一致直接拒绝）；</li>
 *   <li>唯一键 {@code (ds_id, db_name, table_name)} 冲突拒绝；</li>
 *   <li>每次写操作（增/改/启停）写 {@code audit_change_log(action='SEC_LEVEL_CHANGE')}</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminSecLevelController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SecTableLevelMapper mapper;
    private final DsDatasourceMapper dsMapper;
    private final SysUserMapper sysUserMapper;
    private final AuditService auditService;
    private final SecLevelRule secLevelRule;
    private final ObjectMapper objectMapper;

    public AdminSecLevelController(SecTableLevelMapper mapper,
                                   DsDatasourceMapper dsMapper,
                                   SysUserMapper sysUserMapper,
                                   AuditService auditService,
                                   SecLevelRule secLevelRule,
                                   ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.dsMapper = dsMapper;
        this.sysUserMapper = sysUserMapper;
        this.auditService = auditService;
        this.secLevelRule = secLevelRule;
        this.objectMapper = objectMapper;
    }

    // ==================================================================
    // 查询
    // ==================================================================

    /**
     * 分页查询（筛选可空）。
     *
     * @param dsId 数据源过滤：具体 id = 只看该库；-1 = 只看台账行（ds_id IS NULL）；
     *             -2 = 只看已纳管库（排除台账行）；不传 = 不过滤
     */
    @GetMapping("/sec-table-levels")
    @RequiresPerm(ClientPerms.CFG)
    public ApiResponse<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) Long dsId,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String keyword,
            @jakarta.validation.constraints.Min(1) @RequestParam(defaultValue = "1") int page,
            @Min(1) @Max(200) @RequestParam(defaultValue = "20") int size) {
        if (level != null && !level.isBlank() && SecurityLevel.of(level) == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "level 只能是 L1~L4");
        }
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 200);
        List<SecTableLevel> rows = mapper.selectPage(dsId, level, keyword, (p - 1) * s, s);
        long total = mapper.countPage(dsId, level, keyword);
        // 更新人姓名批量查（页内最多 200 行，避免逐行 N+1）
        java.util.Map<Long, String> names = userNamesOf(rows);
        List<Map<String, Object>> records = rows.stream().map(r -> toItem(r, names)).toList();
        return ApiResponse.ok(PageResult.of(records, total, p, s));
    }

    // ==================================================================
    // 新增 / 编辑 / 启停
    // ==================================================================

    @PostMapping("/sec-table-levels")
    @RequiresPerm(ClientPerms.CFG)
    @Transactional
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody SecLevelUpsertRequest req) {
        LoginUser me = CurrentUserHolder.require();
        normalize(req);

        SecTableLevel exists = mapper.selectByUniqueKey(req.dsId(), req.dbName(), req.tableName());
        if (exists != null) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "该表已配置分级：" + req.dbName() + "." + req.tableName() + "（id=" + exists.getId() + "）");
        }
        SecTableLevel row = SecTableLevel.builder()
                .dsId(req.dsId())
                .dbName(req.dbName())
                .tableName(req.tableName())
                .tableComment(req.tableComment())
                .systemName(req.systemName())
                .securityLevel(SecurityLevel.of(req.securityLevel()))
                .hasPersonalInfo(SecurityLevel.of(req.hasPersonalInfo()))
                .hasSensitiveInfo(SecurityLevel.of(req.hasSensitiveInfo()))
                .hasTradeSecret(SecurityLevel.of(req.hasTradeSecret()))
                .securityRemark(req.securityRemark())
                .centerName(req.centerName())
                .deptCode(req.deptCode())
                .opsLevel(req.opsLevel())
                .opsImpact(req.opsImpact())
                .opsRecover(req.opsRecover())
                .status("ACTIVE")
                .remark(req.remark())
                .updatedBy(me.userId())
                .build();
        mapper.insert(row);
        auditChange(row, null, "新增敏感表分级 " + req.dbName() + "." + req.tableName(), me);
        // 清单变了必须立刻失效判定缓存，否则最长 5 分钟仍在用旧等级（文档 §2「管理台写路径主动失效」）
        secLevelRule.evict();
        return ApiResponse.ok(toItem(requireRow(row.getId())));
    }

    @PutMapping("/sec-table-levels/{id}")
    @RequiresPerm(ClientPerms.CFG)
    @Transactional
    public ApiResponse<Map<String, Object>> update(@PathVariable Long id,
                                                   @Valid @RequestBody SecLevelUpsertRequest req) {
        LoginUser me = CurrentUserHolder.require();
        SecTableLevel before = requireRow(id);
        String beforeLevel = before.getSecurityLevel() == null ? null : before.getSecurityLevel().name();
        normalize(req);

        SecTableLevel exists = mapper.selectByUniqueKey(req.dsId(), req.dbName(), req.tableName());
        if (exists != null && !exists.getId().equals(id)) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "该表已配置分级：" + req.dbName() + "." + req.tableName() + "（id=" + exists.getId() + "）");
        }
        // 等级只升不降：新等级低于原等级 → 拒绝（防止人为降级绕过规则）
        if (before.getSecurityLevel() != null
                && SecurityLevel.of(req.securityLevel()).rank() < before.getSecurityLevel().rank()) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "安全等级只能上调不能下调（当前 " + before.getSecurityLevel()
                            + "，收到 " + req.securityLevel() + "）；如需放宽请联系安全负责人评估后调整清单");
        }

        before.setDsId(req.dsId());
        before.setDbName(req.dbName());
        before.setTableName(req.tableName());
        before.setTableComment(req.tableComment());
        before.setSystemName(req.systemName());
        before.setSecurityLevel(SecurityLevel.of(req.securityLevel()));
        before.setHasPersonalInfo(SecurityLevel.of(req.hasPersonalInfo()));
        before.setHasSensitiveInfo(SecurityLevel.of(req.hasSensitiveInfo()));
        before.setHasTradeSecret(SecurityLevel.of(req.hasTradeSecret()));
        before.setSecurityRemark(req.securityRemark());
        before.setCenterName(req.centerName());
        before.setDeptCode(req.deptCode());
        before.setOpsLevel(req.opsLevel());
        before.setOpsImpact(req.opsImpact());
        before.setOpsRecover(req.opsRecover());
        before.setRemark(req.remark());
        before.setUpdatedBy(me.userId());
        mapper.update(before);

        auditChange(requireRow(id), before,
                levelChangeDetail(before, beforeLevel, req.securityLevel(), req.dbName(), req.tableName()),
                me);
        secLevelRule.evict();
        return ApiResponse.ok(toItem(requireRow(id)));
    }

    @PutMapping("/sec-table-levels/{id}/status")
    @RequiresPerm(ClientPerms.CFG)
    @Transactional
    public ApiResponse<Map<String, Object>> toggle(@PathVariable Long id,
                                                   @Valid @RequestBody SecLevelToggleRequest req) {
        LoginUser me = CurrentUserHolder.require();
        SecTableLevel before = requireRow(id);
        mapper.updateStatus(id, req.status(), me.userId());
        auditChange(requireRow(id), before,
                ("ACTIVE".equals(req.status()) ? "启用" : "停用") + "敏感表分级 "
                        + before.getDbName() + "." + before.getTableName(), me);
        // 停用后应立即回到库 tier 现状，不能等 TTL 过期
        secLevelRule.evict();
        return ApiResponse.ok(toItem(requireRow(id)));
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 请求体归一化：表名小写、默认中心、字面值合法性；带 dsId 时以数据源 db_name 为准（V1.4 绑定） */
    private void normalize(SecLevelUpsertRequest req) {
        // 选了所属数据源 → 库名强制取 ds_datasource.db_name（客户端传值忽略），保证判定键一致
        if (req.dsId() != null) {
            DsDatasource ds = dsMapper.selectById(req.dsId());
            if (ds == null || ds.getDeletedAt() != null) {
                throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + req.dsId());
            }
            req.setDbName(ds.getDbName());
        }
        if (req.dsId() == null && (req.dbName() == null || req.dbName().isBlank())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "dsId 与 dbName 至少提供一个（台账行也需 db_name）");
        }
        if (SecurityLevel.of(req.securityLevel()) == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "securityLevel 只能是 L1~L4");
        }
        // 分项依据允许为空（NULL=无该部分），List.of 不收 null → 显式流式遍历
        for (String v : java.util.stream.Stream.of(req.hasPersonalInfo(), req.hasSensitiveInfo(), req.hasTradeSecret()).toList()) {
            if (v != null && !v.isBlank() && SecurityLevel.of(v) == null) {
                throw new BizException(ErrorCode.INVALID_PARAM, "分项依据只能是 L2/L3/L4 或空");
            }
        }
        // 分项就高不得高于最终等级（最终等级 = 分项就高，可手动上调不可下调）
        int basisMax = 0;
        for (String v : java.util.stream.Stream.of(req.hasPersonalInfo(), req.hasSensitiveInfo(), req.hasTradeSecret()).toList()) {
            SecurityLevel l = SecurityLevel.of(v);
            if (l != null) {
                basisMax = Math.max(basisMax, l.rank());
            }
        }
        if (SecurityLevel.of(req.securityLevel()).rank() < basisMax) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "securityLevel（" + req.securityLevel() + "）低于分项依据的最高档（L" + basisMax
                            + "），最终等级须 ≥ 分项就高");
        }
        if (req.tableName() != null) {
            req.setTableName(req.tableName().trim().toLowerCase());
        }
        if (req.dbName() != null) {
            req.setDbName(req.dbName().trim());
        }
        if (req.centerName() == null || req.centerName().isBlank()) {
            req.setCenterName(SecLevelRule.DEFAULT_CENTER);
        }
    }

    /** 审计 detail：等级变了写「分级变更 A → B」，否则写「编辑」 */
    private String levelChangeDetail(SecTableLevel ignored, String beforeLevel,
                                     String newLevel, String dbName, String tableName) {
        if (java.util.Objects.equals(beforeLevel, newLevel)) {
            return "编辑敏感表分级 " + dbName + "." + tableName;
        }
        return "分级变更 " + dbName + "." + tableName + ": " + beforeLevel + " → " + newLevel;
    }

    private SecTableLevel requireRow(Long id) {
        SecTableLevel row = mapper.selectById(id);
        if (row == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "敏感表分级行不存在：" + id);
        }
        return row;
    }

    private void auditChange(SecTableLevel row, SecTableLevel before, String detail, LoginUser me) {
        Map<String, Object> extra = new LinkedHashMap<>();
        if (before != null) {
            extra.put("from", Map.of("securityLevel", before.getSecurityLevel() == null ? null : before.getSecurityLevel().name(),
                    "status", before.getStatus()));
        }
        extra.put("to", Map.of("securityLevel", row.getSecurityLevel() == null ? "" : row.getSecurityLevel().name(),
                "status", row.getStatus()));
        String extraJson;
        try {
            extraJson = objectMapper.writeValueAsString(extra);
        } catch (Exception e) {
            extraJson = null;
        }
        auditService.recordConfig(cn.infocenter.domain.enums.AuditCategory.DATASOURCE,
                AuditAction.TIER_CHANGE, AuditBizType.DATASOURCE,
                row.getId(), row.getDbName() + "." + row.getTableName(),
                row.getDsId(), row.getDbName(),
                before == null ? null : String.valueOf(before.getSecurityLevel()),
                String.valueOf(row.getSecurityLevel()),
                null, extraJson, me);
    }

    private Map<String, Object> toItem(SecTableLevel row) {
        return toItem(row, java.util.Map.of());
    }

    private Map<String, Object> toItem(SecTableLevel row, java.util.Map<Long, String> names) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getId());
        m.put("dsId", row.getDsId());
        m.put("dbName", row.getDbName());
        m.put("tableName", row.getTableName());
        m.put("tableComment", row.getTableComment());
        m.put("systemName", row.getSystemName());
        m.put("securityLevel", row.getSecurityLevel() == null ? null : row.getSecurityLevel().name());
        m.put("securityLevelDesc", row.getSecurityLevel() == null ? null : row.getSecurityLevel().getDesc());
        m.put("hasPersonalInfo", lvl(row.getHasPersonalInfo()));
        m.put("hasSensitiveInfo", lvl(row.getHasSensitiveInfo()));
        m.put("hasTradeSecret", lvl(row.getHasTradeSecret()));
        m.put("securityRemark", row.getSecurityRemark());
        m.put("centerName", row.getCenterName());
        m.put("deptCode", row.getDeptCode());
        m.put("opsLevel", row.getOpsLevel());
        m.put("opsImpact", row.getOpsImpact());
        m.put("opsRecover", row.getOpsRecover());
        m.put("status", row.getStatus());
        m.put("remark", row.getRemark());
        m.put("updatedBy", row.getUpdatedBy());
        m.put("updatedByName", row.getUpdatedBy() == null ? null : names.get(row.getUpdatedBy()));
        m.put("createdAt", fmt(row.getCreatedAt()));
        m.put("updatedAt", fmt(row.getUpdatedAt()));
        return m;
    }

    /** 批量取更新人姓名（查不到的行不抛错，前端退回显示 ID） */
    private java.util.Map<Long, String> userNamesOf(List<SecTableLevel> rows) {
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
        for (SecTableLevel r : rows) {
            if (r.getUpdatedBy() != null) {
                ids.add(r.getUpdatedBy());
            }
        }
        if (ids.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Long, String> out = new java.util.HashMap<>();
        for (cn.infocenter.domain.entity.SysUser u : sysUserMapper.selectByIds(new java.util.ArrayList<>(ids))) {
            out.put(u.getId(), u.getName());
        }
        return out;
    }

    private static String lvl(SecurityLevel l) {
        return l == null ? null : l.name();
    }

    private static String fmt(java.time.LocalDateTime t) {
        return t == null ? null : t.format(TS);
    }
}
