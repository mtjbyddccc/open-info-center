package cn.infocenter.admin.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 管理台请求体（契约见 `server/api/05-admin.md`）。
 */
public final class AdminRequests {

    private AdminRequests() {
    }

    /**
     * 管理员预建档（§2.0）。
     *
     * @param username   登录名（唯一，登录匹配键）
     * @param wecomUserid 企微 UserID，缺省与 username 同值
     * @param name       姓名
     * @param deptName   部门名
     * @param mobile     手机号
     * @param roleCodes  初始角色（可空 = 仅建档不赋权）
     * @param reason     建档原因（写审计，必填）
     */
    public record CreateUserRequest(
            @NotBlank(message = "缺少登录名") String username,
            String wecomUserid,
            @NotBlank(message = "缺少姓名") String name,
            String deptName,
            String mobile,
            List<String> roleCodes,
            @NotBlank(message = "缺少建档原因") String reason) {
    }

    /**
     * 调整用户角色（§2.2）：全量替换式。
     *
     * @param roleCodes 目标角色全集；空数组 = 清空角色
     * @param reason    调整原因（写审计，必填）
     */
    public record UpdateRolesRequest(
            @NotNull(message = "缺少 roleCodes") List<String> roleCodes,
            @NotBlank(message = "缺少调整原因") String reason) {
    }

    /**
     * 启用 / 禁用账号（§2.3）。
     *
     * <p>`LEFT` 由企微同步维护，接口不允许设置。
     */
    public record UpdateStatusRequest(
            @NotBlank(message = "缺少目标状态") String status,
            @NotBlank(message = "缺少变更原因") String reason) {
    }

    /**
     * 新建自定义角色（§2.5）。
     *
     * @param roleCode    角色编码（唯一，大写字母/数字/下划线；功能权限的契约键）
     * @param roleName    显示名
     * @param description 说明
     * @param perms       功能权限点短码（至少 1 个，取值见 {@code ClientPerms}）
     * @param reason      创建原因（写审计，必填）
     */
    public record CreateRoleRequest(
            @NotBlank(message = "缺少角色编码") @Size(max = 32, message = "角色编码不能超过 32 字符") String roleCode,
            @NotBlank(message = "缺少角色名称") @Size(max = 64, message = "角色名称不能超过 64 字符") String roleName,
            @Size(max = 255, message = "角色说明不能超过 255 字符") String description,
            @NotEmpty(message = "缺少权限点") List<String> perms,
            @NotBlank(message = "缺少创建原因") String reason) {
    }

    /**
     * 修改自定义角色（§2.5）。
     *
     * <p>角色编码不可改（它是功能权限的契约键，改名会让审计里的历史记录对不上）；
     * 系统角色（{@code is_locked=1}）不允许通过本接口修改。
     *
     * @param perms 权限点全集（全量替换式）
     */
    public record UpdateRoleRequest(
            @NotBlank(message = "缺少角色名称") @Size(max = 64, message = "角色名称不能超过 64 字符") String roleName,
            @Size(max = 255, message = "角色说明不能超过 255 字符") String description,
            @NotEmpty(message = "缺少权限点") List<String> perms,
            @NotBlank(message = "缺少变更原因") String reason) {
    }

    /**
     * 授权项（§4.2 内嵌）。
     */
    public record GrantUpsertItem(
            @NotNull(message = "缺少 userId") Long userId,
            @NotNull(message = "缺少 dsId") Long dsId,
            /** `*` = 整库；缺省按 `*` 处理 */
            String tableName,
            Boolean canQuery,
            Boolean canSubmit) {
    }

    /**
     * 批量设置授权（§4.2）。
     *
     * @param items  最多 100 条
     * @param reason 调整原因（写审计，必填）
     */
    public record UpdateGrantsRequest(
            @NotEmpty(message = "items 不能为空") List<GrantUpsertItem> items,
            @NotBlank(message = "缺少调整原因") String reason) {
    }

    /**
     * 审核人候选项（§5.2 内嵌）。
     */
    public record AuditorUpsertItem(
            @NotNull(message = "缺少 userId") Long userId,
            /** AUDITOR / OWNER */
            @NotBlank(message = "缺少 auditorKind") String auditorKind,
            Boolean isActive) {
    }

    /**
     * 调整审核人候选池（§5.2）：全量替换式。
     */
    public record UpdateAuditorsRequest(
            @NotEmpty(message = "items 不能为空") List<AuditorUpsertItem> items,
            @NotBlank(message = "缺少调整原因") String reason) {
    }

    /**
     * 单个账号凭证（§3.2 内嵌）。
     *
     * <p>{@code password} 只出现在本请求体里，服务端 AES-256-GCM 加密落库后<b>不可再读取</b>。
     *
     * @param credType RO_READONLY / RW_EXEC / RW_ADMIN
     */
    public record DsCredentialUpsertItem(
            @NotBlank(message = "缺少 credType") String credType,
            @NotBlank(message = "缺少账号名") String username,
            @NotBlank(message = "缺少口令") String password) {
    }

    /**
     * 登记 / 修改数据源（§3.2、§3.3）。
     *
     * <p>{@code credentials} 在修改时可空（不动凭证）；非空时按 {@code credType} 整体替换口令。
     *
     * @param tier              L1 / L2 / L3
     * @param status            ENABLED / DISABLED（修改时可空 = 不动）
     * @param tierChangeReason  L1↔L3 跨级变更必填（FR-DS-4 敏感操作）
     */
    public record DsUpsertRequest(
            @NotBlank(message = "缺少数据源编码") @Size(max = 32, message = "数据源编码不能超过 32 字符") String dsCode,
            @NotBlank(message = "缺少数据源名称") @Size(max = 128, message = "名称不能超过 128 字符") String dsName,
            @NotBlank(message = "缺少数据库类型") String dbType,
            @NotBlank(message = "缺少主机地址") String host,
            @NotNull(message = "缺少端口") Integer port,
            @NotBlank(message = "缺少库名") String dbName,
            String schemaName,
            @NotBlank(message = "缺少分级") String tier,
            Integer exportRowThreshold,
            Boolean isStmtWhitelistEnabled,
            String roIpWhitelist,
            Integer connectTimeoutSec,
            Integer maxConnections,
            String remark,
            String status,
            List<DsCredentialUpsertItem> credentials,
            /** L1↔L3 跨级变更原因 */
            String tierChangeReason,
            @NotBlank(message = "缺少变更原因") String reason) {
    }

    /**
     * 轮换凭证（§3.4）。
     *
     * <p>只换口令，不动账号名（账号名变更属于改配置，走 §3.3）。
     */
    public record RotateCredentialRequest(
            @NotBlank(message = "缺少 credType") String credType,
            @NotBlank(message = "缺少新口令") String newPassword) {
    }

    /**
     * 测试数据源连通性（登记弹窗的「测试连接」）。
     *
     * <p>测的是<b>表单里还没保存</b>的临时值 —— 管理员经常在保存后才发现端口写错，
     * 那时候已经落了一条连不上的配置。这里允许传入明文的临时口令：它只在本次请求内
     * 用于驱动握手，<b>不落库、不写审计、不进日志</b>。
     *
     * @param dbType   MYSQL / SQLSERVER
     * @param password 临时口令（不落库；仅为本次握手使用）
     */
    public record DsTestConnectionRequest(
            @NotBlank(message = "缺少数据库类型") String dbType,
            @NotBlank(message = "缺少主机地址") String host,
            @NotNull(message = "缺少端口") Integer port,
            @NotBlank(message = "缺少库名") String dbName,
            @NotBlank(message = "缺少账号名") String username,
            @NotBlank(message = "缺少口令") String password) {
    }

    /**
     * 修改策略矩阵行（§6.2）。
     *
     * <p>{@code dsTier} / {@code stmtClass} 不可改，故不在请求体里。
     */
    public record UpdatePolicyRequest(
            @NotNull(message = "缺少 minApprovers") @Min(value = 0, message = "minApprovers 不能小于 0")
            @Max(value = 10, message = "minApprovers 不能大于 10") Integer minApprovers,
            @NotNull(message = "缺少 requireOwner") Boolean requireOwner,
            Boolean notifyAuditors,
            Boolean enabled,
            @NotBlank(message = "缺少调整原因") String reason) {
    }

    /**
     * 新增 / 编辑敏感表分级（V12）。
     *
     * <p>等级与分项依据都是 L1~L4 字面值；分项为空 = 无该部分（原文档「否」）。
     *
     * @param dsId         数据源 id（库未纳管时 null，仅作台账）
     * @param dbName       库名（dsId 为空时必填）
     * @param tableName    表名（保存前归一为小写）
     * @param securityLevel 最终安全等级 L1~L4（须 ≥ 三个分项就高）
     */
    public static class SecLevelUpsertRequest {
        @Min(value = 1, message = "dsId 非法")
        private Long dsId;
        @Size(max = 128, message = "dbName 超长")
        private String dbName;
        @NotBlank(message = "缺少表名")
        @Size(max = 128, message = "tableName 超长")
        private String tableName;
        @Size(max = 255, message = "tableComment 超长")
        private String tableComment;
        @Size(max = 64, message = "systemName 超长")
        private String systemName;
        @NotBlank(message = "缺少安全等级")
        @Pattern(regexp = "L[1-4]", message = "securityLevel 只能是 L1~L4")
        private String securityLevel;
        @Pattern(regexp = "L[2-4]", message = "分项依据只能是 L2/L3/L4 或空")
        private String hasPersonalInfo;
        @Pattern(regexp = "L[2-4]", message = "分项依据只能是 L2/L3/L4 或空")
        private String hasSensitiveInfo;
        @Pattern(regexp = "L[2-4]", message = "分项依据只能是 L2/L3/L4 或空")
        private String hasTradeSecret;
        @Size(max = 255, message = "securityRemark 超长")
        private String securityRemark;
        @Size(max = 100, message = "centerName 超长")
        private String centerName;
        @Size(max = 50, message = "deptCode 超长")
        private String deptCode;
        @Size(max = 8, message = "opsLevel 非法")
        @Pattern(regexp = "L[1-4]", message = "opsLevel 只能是 L1~L4 或空")
        private String opsLevel;
        @Size(max = 8, message = "opsImpact 非法")
        private String opsImpact;
        @Size(max = 8, message = "opsRecover 非法")
        private String opsRecover;
        @Size(max = 255, message = "remark 超长")
        private String remark;

        public Long dsId() { return dsId; }
        public void setDsId(Long v) { this.dsId = v; }
        public String dbName() { return dbName; }
        public void setDbName(String v) { this.dbName = v; }
        public String tableName() { return tableName; }
        public void setTableName(String v) { this.tableName = v; }
        public String tableComment() { return tableComment; }
        public void setTableComment(String v) { this.tableComment = v; }
        public String systemName() { return systemName; }
        public void setSystemName(String v) { this.systemName = v; }
        public String securityLevel() { return securityLevel; }
        public void setSecurityLevel(String v) { this.securityLevel = v; }
        public String hasPersonalInfo() { return hasPersonalInfo; }
        public void setHasPersonalInfo(String v) { this.hasPersonalInfo = v; }
        public String hasSensitiveInfo() { return hasSensitiveInfo; }
        public void setHasSensitiveInfo(String v) { this.hasSensitiveInfo = v; }
        public String hasTradeSecret() { return hasTradeSecret; }
        public void setHasTradeSecret(String v) { this.hasTradeSecret = v; }
        public String securityRemark() { return securityRemark; }
        public void setSecurityRemark(String v) { this.securityRemark = v; }
        public String centerName() { return centerName; }
        public void setCenterName(String v) { this.centerName = v; }
        public String deptCode() { return deptCode; }
        public void setDeptCode(String v) { this.deptCode = v; }
        public String opsLevel() { return opsLevel; }
        public void setOpsLevel(String v) { this.opsLevel = v; }
        public String opsImpact() { return opsImpact; }
        public void setOpsImpact(String v) { this.opsImpact = v; }
        public String opsRecover() { return opsRecover; }
        public void setOpsRecover(String v) { this.opsRecover = v; }
        public String remark() { return remark; }
        public void setRemark(String v) { this.remark = v; }
    }

    /**
     * 启停敏感表分级行（V12）。
     */
    public record SecLevelToggleRequest(
            @NotBlank(message = "缺少状态") @Pattern(regexp = "ACTIVE|DISABLED", message = "status 只能是 ACTIVE / DISABLED")
            String status) {
    }
}
