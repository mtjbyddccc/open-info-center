package cn.infocenter.admin;

import cn.infocenter.admin.dto.AdminDtos.DatasourceItem;
import cn.infocenter.admin.dto.AdminDtos.DsCredentialItem;
import cn.infocenter.admin.dto.AdminRequests.DsCredentialUpsertItem;
import cn.infocenter.admin.dto.AdminRequests.DsTestConnectionRequest;
import cn.infocenter.admin.dto.AdminRequests.DsUpsertRequest;
import cn.infocenter.admin.dto.AdminRequests.RotateCredentialRequest;
import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.crypto.AesGcm;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.CredentialProperties;
import cn.infocenter.domain.entity.DsCredential;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.CredStatus;
import cn.infocenter.domain.enums.CredType;
import cn.infocenter.domain.enums.DbType;
import cn.infocenter.domain.enums.DsStatus;
import cn.infocenter.domain.enums.DsTier;
import cn.infocenter.mapper.DsCredentialMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据源登记与凭证管理（契约见 `server/api/05-admin.md` §3）。
 *
 * <p><b>口令的一生</b>：出现在请求体 → 立即 AES-256-GCM 加密 →
 * 只有 {@code secret_cipher / secret_iv} 落库 → 除服务端 Executor 外无人能还原。
 * 管理员也拿不回明文（这是设计意图，不是缺陷）。
 *
 * <p><b>为什么不给「查看口令」接口</b>：一旦可读，日志、缓存、前端内存都会成为泄漏面。
 * 忘记口令的唯一处理方式是轮换。
 *
 * <p><b>关于凭证齐备度</b>：契约原文要求 RO_READONLY / RW_EXEC / RW_ADMIN 三类齐全。
 * 实现上放宽为 <b>RO_READONLY 必填</b>——没有只读账号连查询都跑不了，而 {@code RW_ADMIN}
 * 服务于视图代理/收敛（Phase 1 未启用），强制要求会挡住正常登记。缺失 RW_EXEC 时
 * 工单执行会明确落 {@code CRED_MISSING}，不会静默失败。
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminDatasourceController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 当前密钥版本标识；轮换主密钥时递增（旧记录保留原值） */
    private static final String SECRET_KEY_ID = "v1";

    private final DsDatasourceMapper dsMapper;
    private final DsCredentialMapper credMapper;
    private final CredentialProperties credentialProperties;
    private final AuditService auditService;
    private final DatasourceConnectionTester connectionTester;

    public AdminDatasourceController(DsDatasourceMapper dsMapper,
                                     DsCredentialMapper credMapper,
                                     CredentialProperties credentialProperties,
                                     AuditService auditService,
                                     DatasourceConnectionTester connectionTester) {
        this.dsMapper = dsMapper;
        this.credMapper = credMapper;
        this.credentialProperties = credentialProperties;
        this.auditService = auditService;
        this.connectionTester = connectionTester;
    }

    // ==================================================================
    // §3.2 登记数据源
    // ==================================================================

    /**
     * 登记数据源（含凭证加密落库）。
     *
     * <p>审计：{@code DATASOURCE / CREATE}，{@code extra} 只记「配了哪几类账号」，
     * <b>绝不记口令</b>。
     */
    @PostMapping("/datasources")
    @RequiresPerm(ClientPerms.DS)
    @Transactional
    public ApiResponse<DatasourceItem> create(@Valid @RequestBody DsUpsertRequest req) {
        LoginUser me = CurrentUserHolder.require();

        if (dsMapper.selectByCode(req.dsCode().trim()) != null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "数据源编码已存在：" + req.dsCode());
        }
        List<DsCredentialUpsertItem> creds = req.credentials();
        if (creds == null || creds.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "至少需要配置一个 RO_READONLY 只读账号");
        }
        boolean hasRo = creds.stream().anyMatch(c -> "RO_READONLY".equalsIgnoreCase(c.credType()));
        if (!hasRo) {
            throw new BizException(ErrorCode.INVALID_PARAM, "缺少 RO_READONLY 只读账号（没有它无法执行任何查询）");
        }

        DsDatasource ds = DsDatasource.builder()
                .dsCode(req.dsCode().trim())
                .dsName(req.dsName().trim())
                .dbType(parseEnum(DbType.class, req.dbType(), "dbType"))
                .host(req.host().trim())
                .port(req.port())
                .dbName(req.dbName().trim())
                .schemaName(req.schemaName())
                .tier(parseEnum(DsTier.class, req.tier(), "tier"))
                .status(req.status() == null ? DsStatus.ENABLED : parseEnum(DsStatus.class, req.status(), "status"))
                .exportRowThreshold(req.exportRowThreshold())
                .isStmtWhitelistEnabled(req.isStmtWhitelistEnabled() == null ? Boolean.TRUE : req.isStmtWhitelistEnabled())
                .roIpWhitelist(req.roIpWhitelist())
                .connectTimeoutSec(req.connectTimeoutSec())
                .maxConnections(req.maxConnections())
                .remark(req.remark())
                .createdBy(me.userId())
                .updatedBy(me.userId())
                .build();
        dsMapper.insert(ds);

        List<String> configured = new ArrayList<>();
        for (DsCredentialUpsertItem c : creds) {
            CredType type = parseEnum(CredType.class, c.credType(), "credType");
            upsertCredential(ds.getId(), type, c.username().trim(), c.password(), me.userId());
            configured.add(type.name());
        }

        auditService.recordConfig(AuditCategory.DATASOURCE, AuditAction.CREATE, AuditBizType.DATASOURCE,
                ds.getId(), ds.getDsCode(), ds.getId(), ds.getDsName(),
                null, ds.getTier().name(), req.reason(),
                "{\"credentials\":" + toJsonArray(configured) + "}", me);

        return ApiResponse.ok(toItem(ds));
    }

    // ==================================================================
    // §3.3 修改数据源
    // ==================================================================

    /**
     * 修改数据源配置。
     *
     * <p>三类变更各自留不同审计动作，因为它们的风险等级完全不同：
     * <ul>
     *   <li>{@code tier} → {@code TIER_CHANGE}（L3↔L1 跨级必须给理由）；</li>
     *   <li>{@code isStmtWhitelistEnabled} → {@code WHITELIST_TOGGLE}（止血阀开关）；</li>
     *   <li>{@code status} → {@code STATUS_CHANGE}（停用后该库所有授权即时失效）。</li>
     * </ul>
     */
    @PutMapping("/datasources/{dsId}")
    @RequiresPerm(ClientPerms.DS)
    @Transactional
    public ApiResponse<DatasourceItem> update(@PathVariable Long dsId,
                                              @Valid @RequestBody DsUpsertRequest req) {
        LoginUser me = CurrentUserHolder.require();
        DsDatasource before = requireDs(dsId);

        // 编码撞车检查：允许改成自己原来的编码
        DsDatasource byCode = dsMapper.selectByCode(req.dsCode().trim());
        if (byCode != null && !byCode.getId().equals(dsId)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "数据源编码已被占用：" + req.dsCode());
        }

        DsTier newTier = parseEnum(DsTier.class, req.tier(), "tier");
        String oldTierName = before.getTier() == null ? null : before.getTier().name();
        boolean tierChanged = !newTier.name().equals(oldTierName);
        if (tierChanged && isCrossLevel(oldTierName, newTier.name())
                && (req.tierChangeReason() == null || req.tierChangeReason().isBlank())) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "L3↔L1 跨级变更（核心生产 ↔ 开发测试）属于敏感操作，必须填写 tierChangeReason");
        }

        Boolean newWhitelist = req.isStmtWhitelistEnabled();
        boolean whitelistChanged = newWhitelist != null
                && !newWhitelist.equals(Boolean.TRUE.equals(before.getIsStmtWhitelistEnabled()));

        DsStatus newStatus = req.status() == null ? null : parseEnum(DsStatus.class, req.status(), "status");
        boolean statusChanged = newStatus != null && newStatus != before.getStatus();

        DsDatasource patch = DsDatasource.builder()
                .id(dsId)
                .dsCode(req.dsCode().trim())
                .dsName(req.dsName().trim())
                .dbType(parseEnum(DbType.class, req.dbType(), "dbType"))
                .host(req.host().trim())
                .port(req.port())
                .dbName(req.dbName().trim())
                .schemaName(req.schemaName())
                .tier(newTier)
                .status(newStatus)
                .exportRowThreshold(req.exportRowThreshold())
                .isStmtWhitelistEnabled(newWhitelist)
                .roIpWhitelist(req.roIpWhitelist())
                .connectTimeoutSec(req.connectTimeoutSec())
                .maxConnections(req.maxConnections())
                .remark(req.remark())
                .updatedBy(me.userId())
                .build();
        dsMapper.update(patch);

        if (tierChanged) {
            auditService.recordConfig(AuditCategory.DATASOURCE, AuditAction.TIER_CHANGE, AuditBizType.DATASOURCE,
                    dsId, before.getDsCode(), dsId, before.getDsName(),
                    oldTierName, newTier.name(),
                    req.tierChangeReason() == null ? req.reason() : req.tierChangeReason(),
                    "{\"tier\":{\"from\":\"" + oldTierName + "\",\"to\":\"" + newTier.name() + "\"}}", me);
        }
        if (whitelistChanged) {
            auditService.recordConfig(AuditCategory.DATASOURCE, AuditAction.WHITELIST_TOGGLE, AuditBizType.DATASOURCE,
                    dsId, before.getDsCode(), dsId, before.getDsName(),
                    String.valueOf(Boolean.TRUE.equals(before.getIsStmtWhitelistEnabled())),
                    String.valueOf(newWhitelist), req.reason(), null, me);
        }
        if (statusChanged) {
            auditService.recordConfig(AuditCategory.DATASOURCE, AuditAction.STATUS_CHANGE, AuditBizType.DATASOURCE,
                    dsId, before.getDsCode(), dsId, before.getDsName(),
                    before.getStatus() == null ? null : before.getStatus().name(),
                    newStatus.name(), req.reason(), null, me);
        }
        if (!tierChanged && !whitelistChanged && !statusChanged) {
            auditService.recordConfig(AuditCategory.DATASOURCE, AuditAction.UPDATE, AuditBizType.DATASOURCE,
                    dsId, before.getDsCode(), dsId, before.getDsName(),
                    null, null, req.reason(), null, me);
        }

        // 凭证可选：非空即按 credType 整体替换口令
        if (req.credentials() != null && !req.credentials().isEmpty()) {
            List<String> rotated = new ArrayList<>();
            for (DsCredentialUpsertItem c : req.credentials()) {
                CredType type = parseEnum(CredType.class, c.credType(), "credType");
                upsertCredential(dsId, type, c.username().trim(), c.password(), me.userId());
                rotated.add(type.name());
            }
            auditService.recordConfig(AuditCategory.DATASOURCE, AuditAction.CRED_ROTATE, AuditBizType.CREDENTIAL,
                    dsId, before.getDsCode(), dsId, before.getDsName(),
                    null, null, "修改数据源时同步更新凭证",
                    "{\"credentials\":" + toJsonArray(rotated) + "}", me);
        }

        return ApiResponse.ok(toItem(requireDs(dsId)));
    }

    // ==================================================================
    // §3.5 测试连接（登记弹窗用，不落库）
    // ==================================================================

    /**
     * 用表单里的临时参数试连一次目标库。
     *
     * <p><b>为什么必须先测再存</b>：登记时把 host/port/口令写错是常态，而凭证一旦落库
     * 就无法读回，改错只能走轮换。保存前实测一次能挡掉绝大多数「登记完发现连不上」。
     *
     * <p><b>不写审计、不落库</b>：这只是一个探测动作，没有状态变更；
     * 口令只在本次请求内使用（驱动握手），请求结束即丢弃。
     *
     * <p>失败返回 {@code ok=false} 而不是抛异常 —— 「连不上」是测试的<b>结论</b>，
     * 不是接口错误，用 200 + 结构化结论才能让前端把分类提示渲染出来。
     */
    @PostMapping("/datasources/test-connection")
    @RequiresPerm(ClientPerms.DS)
    public ApiResponse<Map<String, Object>> testConnection(
            @Valid @RequestBody DsTestConnectionRequest req) {
        DatasourceConnectionTester.Result r = connectionTester.test(
                req.dbType(), req.host(), req.port(), req.dbName(), req.username(), req.password());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ok", r.ok());
        data.put("durationMs", r.durationMs());
        if (r.ok()) {
            data.put("dbVersion", r.dbVersion());
            data.put("username", r.username());
            data.put("message", "连接成功");
        } else {
            data.put("errorType", r.errorType());
            data.put("errorMsg", r.errorMsg());
            data.put("message", r.errorMsg());
            data.putAll(DatasourceConnectionTester.hintOf(r.errorType()));
        }
        return ApiResponse.ok(data);
    }

    // ==================================================================
    // §3.4 轮换凭证
    // ==================================================================
    /**
     * 查看某数据源已配置的账号类型与轮换时间（<b>不含口令</b>）。
     *
     * <p>管理台需要知道「这个库配了几类账号、上次轮换是什么时候」——
     * 缺 RW_EXEC 的库提单后一定执行失败，提前暴露比事后查日志好。
     */
    @GetMapping("/datasources/{dsId}/credentials")
    @RequiresPerm(ClientPerms.DS)
    public ApiResponse<List<DsCredentialItem>> listCredentials(@PathVariable Long dsId) {
        requireDs(dsId);
        return ApiResponse.ok(toCredentialItems(credMapper.selectByDsId(dsId)));
    }

    /**
     * 轮换指定类型的凭证口令。
     *
     * <p><b>实现取舍</b>：契约描述的「旧凭证 ROTATING → 新建 ACTIVE → 旧 DISABLED」是
     * 为「新旧并存过渡期」设计的。Phase 1 是单实例服务端执行，没有过渡期需求，
     * 而真按三态新插一行会让 {@code selectByDsIdAndType} 查到多行（历史行 + 新行），
     * 反而引入歧义。因此这里<b>原地更新密文</b>：口令换了、行还是那一行，
     * 轮换痕迹靠 {@code last_rotated_at / rotate_by} 与审计日志保留。
     */
    @PostMapping("/datasources/{dsId}/credentials/rotate")
    @RequiresPerm(ClientPerms.DS)
    @Transactional
    public ApiResponse<Map<String, Object>> rotate(@PathVariable Long dsId,
                                                   @Valid @RequestBody RotateCredentialRequest req) {
        LoginUser me = CurrentUserHolder.require();
        DsDatasource ds = requireDs(dsId);
        CredType type = parseEnum(CredType.class, req.credType(), "credType");

        DsCredential existing = credMapper.selectByDsIdAndType(dsId, type);
        if (existing == null) {
            throw new BizException(ErrorCode.NOT_FOUND,
                    "该数据源尚未配置 " + type.name() + " 账号，请先通过修改数据源补齐");
        }

        AesGcm.Result enc = encryptPassword(req.newPassword());
        credMapper.updateSecret(existing.getId(), existing.getUsername(),
                enc.cipher(), enc.iv(), SECRET_KEY_ID, me.userId());

        auditService.recordConfig(AuditCategory.DATASOURCE, AuditAction.CRED_ROTATE, AuditBizType.CREDENTIAL,
                existing.getId(), ds.getDsCode(), dsId, ds.getDsName(),
                null, null,
                "轮换 " + type.name() + " 口令（账号 " + existing.getUsername() + "）",
                "{\"credType\":\"" + type.name() + "\",\"username\":\"" + existing.getUsername() + "\"}", me);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("credType", type.name());
        data.put("status", CredStatus.ACTIVE.name());
        data.put("lastRotatedAt", java.time.LocalDateTime.now().format(TS));
        return ApiResponse.ok(data);
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 新建或原地更新某类型凭证 */
    private void upsertCredential(Long dsId, CredType type, String username, String password, Long operatorId) {
        AesGcm.Result enc = encryptPassword(password);
        DsCredential existing = credMapper.selectByDsIdAndType(dsId, type);
        if (existing == null) {
            DsCredential fresh = DsCredential.builder()
                    .dsId(dsId)
                    .credType(type)
                    .username(username)
                    .secretCipher(enc.cipher())
                    .secretIv(enc.iv())
                    .secretKeyId(SECRET_KEY_ID)
                    .status(CredStatus.ACTIVE)
                    .rotateBy(operatorId)
                    .build();
            credMapper.insert(fresh);
        } else {
            credMapper.updateSecret(existing.getId(), username, enc.cipher(), enc.iv(), SECRET_KEY_ID, operatorId);
            if (existing.getStatus() != CredStatus.ACTIVE) {
                credMapper.updateStatus(existing.getId(), CredStatus.ACTIVE);
            }
        }
    }

    /** 口令 → AES-256-GCM 密文；主密钥缺失时明确报错而不是写入不可用凭证 */
    private AesGcm.Result encryptPassword(String plain) {
        if (plain == null || plain.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "口令不能为空");
        }
        String key = credentialProperties == null ? null : credentialProperties.getKey();
        if (key == null || key.isBlank()) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "服务端未配置凭证主密钥（INFOCENTER_CREDENTIAL_KEY），无法加密口令");
        }
        try {
            return AesGcm.encrypt(AesGcm.decodeKey(key), plain.getBytes(StandardCharsets.UTF_8));
        } catch (AesGcm.AesGcmException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "凭证加密失败：" + e.getMessage());
        }
    }

    private DsDatasource requireDs(Long dsId) {
        DsDatasource ds = dsMapper.selectById(dsId);
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + dsId);
        }
        return ds;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String raw, String field) {
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase());
        } catch (Exception e) {
            throw new BizException(ErrorCode.INVALID_PARAM, "未知的 " + field + "：" + raw);
        }
    }

    /** L1（开发测试）与 L3（核心生产）之间跨越，视为跨级敏感变更 */
    private static boolean isCrossLevel(String from, String to) {
        if (from == null || to == null) {
            return false;
        }
        return ("L1".equals(from) && "L3".equals(to)) || ("L3".equals(from) && "L1".equals(to));
    }

    private static String toJsonArray(List<String> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(values.get(i)).append('"');
        }
        return sb.append(']').toString();
    }

    private static DatasourceItem toItem(DsDatasource d) {
        return new DatasourceItem(
                d.getId(), d.getDsCode(), d.getDsName(),
                d.getDbType() == null ? null : d.getDbType().name(),
                d.getHost(), d.getPort(), d.getDbName(),
                d.getTier() == null ? null : d.getTier().name(),
                d.getStatus() == null ? null : d.getStatus().name(),
                d.getExportRowThreshold(),
                Boolean.TRUE.equals(d.getIsStmtWhitelistEnabled()),
                d.getRemark());
    }

    /** 供列表视图复用的凭证明细（不含口令） */
    static List<DsCredentialItem> toCredentialItems(List<DsCredential> rows) {
        List<DsCredentialItem> items = new ArrayList<>();
        if (rows == null) {
            return items;
        }
        for (DsCredential c : rows) {
            items.add(new DsCredentialItem(
                    c.getId(),
                    c.getCredType() == null ? null : c.getCredType().name(),
                    c.getUsername(),
                    c.getStatus() == null ? null : c.getStatus().name(),
                    c.getLastRotatedAt() == null ? null : c.getLastRotatedAt().format(TS)));
        }
        return items;
    }
}
