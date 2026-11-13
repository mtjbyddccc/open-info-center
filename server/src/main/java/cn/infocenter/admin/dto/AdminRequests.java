package cn.infocenter.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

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
}
