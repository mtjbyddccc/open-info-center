package cn.infocenter.admin.dto;

import java.util.List;

/**
 * 管理台 DTO 集合（契约见 `server/api/05-admin.md`）。
 *
 * <p>这些是<b>出参</b>，全部为响应视图；请求体单独定义（见同包下 `*Request`）。
 * 手机号等 PII 一律掩码返回（`138****5678`）。
 */
public final class AdminDtos {

    private AdminDtos() {
    }

    /**
     * 用户列表项（§2.1）。
     *
     * @param userId         sys_user.id
     * @param username       登录名
     * @param wecomUserid    企微 UserID（展示/审计属性，可能为空）
     * @param name           姓名
     * @param deptName       部门名（纯属性，不参与权限计算）
     * @param mobile         手机号，已掩码
     * @param status         ACTIVE / DISABLED / LEFT
     * @param roleCodes      持有角色 code
     * @param roleTxt        角色显示名（「普通用户、审核人」）
     * @param lastLoginAt    最近登录时间（旧表无此列，恒 null，以审计为准）
     * @param dsGrantCount   已授权数据源数
     */
    public record AdminUserItem(
            Long userId,
            String username,
            String wecomUserid,
            String name,
            String deptName,
            String mobile,
            String status,
            List<String> roleCodes,
            String roleTxt,
            String lastLoginAt,
            int dsGrantCount) {
    }

    /**
     * 角色清单项（§2.4）。
     */
    public record RoleItem(
            Long roleId,
            String roleCode,
            String roleName,
            String roleType,
            boolean isLocked,
            String description,
            /** 该角色对应的功能权限点（代码里 RolePerms 是唯一真相） */
            List<String> perms) {
    }

    /**
     * 数据源清单项（§3.1 只读视图）。
     *
     * <p>只暴露配置属性，不含任何账号 / 密码字段。
     *
     * @param dsId                  ds_datasource.id
     * @param dsCode                业务编码（唯一）
     * @param dsName                显示名
     * @param dbType                MYSQL / SQLSERVER
     * @param host                  主机
     * @param port                  端口
     * @param dbName                库名
     * @param tier                  L1 / L2 / L3
     * @param status                ENABLED / DISABLED
     * @param exportRowThreshold    导出超过此行数须走 EXPORT 工单
     * @param isStmtWhitelistEnabled 是否启用语句放行名单（止血阀）
     * @param remark                备注
     */
    public record DatasourceItem(
            Long dsId,
            String dsCode,
            String dsName,
            String dbType,
            String host,
            Integer port,
            String dbName,
            String tier,
            String status,
            Integer exportRowThreshold,
            boolean isStmtWhitelistEnabled,
            String remark) {
    }

    /**
     * 授权清单项（§4.1）。
     *
     * @param grantId       sys_user_ds_grant.id
     * @param tableName     `*` = 整库
     * @param dsTier        数据源分级 L1/L2/L3（授权清单里必须能看到库有多敏感）
     */
    public record GrantItem(
            Long grantId,
            Long userId,
            String userName,
            String deptName,
            Long dsId,
            String dsName,
            String dsCode,
            String dsTier,
            String tableName,
            boolean canQuery,
            boolean canSubmit,
            String grantedByName,
            String grantedAt,
            String updatedAt) {
    }

    /**
     * 审核人候选项（§5.1）。
     *
     * @param auditorKind AUDITOR / OWNER
     * @param isActive    是否启用（停用不删除，供审计追溯）
     */
    public record DsAuditorItem(
            Long id,
            Long dsId,
            Long userId,
            String userName,
            String deptName,
            String auditorKind,
            boolean isActive) {
    }

    /**
     * 数据源凭证视图（§3.1 明细）—— <b>不含任何口令字段</b>。
     *
     * <p>只回答「配了几类账号、叫什么名字、什么时候轮换过」，
     * 口令本身入库后不可读，连管理员也拿不回来。
     *
     * @param credType      RO_READONLY / RW_EXEC / RW_ADMIN
     * @param status        ACTIVE / ROTATING / DISABLED
     * @param lastRotatedAt 上次轮换时间
     */
    public record DsCredentialItem(
            Long credId,
            String credType,
            String username,
            String status,
            String lastRotatedAt) {
    }

    /**
     * 策略矩阵行（§6.1）。
     *
     * @param minApprovers 0=免审批 / 1=单人 / ≥2=会签
     * @param requireOwner 审批人里是否必须含 1 名数据 Owner
     */
    public record PolicyMatrixItem(
            Long id,
            String dsTier,
            String stmtClass,
            int minApprovers,
            boolean requireOwner,
            boolean notifyAuditors,
            boolean enabled,
            String updatedByName,
            String updatedAt) {
    }
}
