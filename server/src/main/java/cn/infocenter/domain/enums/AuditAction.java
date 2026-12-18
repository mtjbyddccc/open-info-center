package cn.infocenter.domain.enums;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 审计具体动作字典（{@code audit_change_log.action}）。
 *
 * <p>取值按 {@link AuditCategory} 分组，见 {@code doc/db_design/05-审计域.md} §2 ②。
 *
 * <p><b>为什么用字符串常量而不是枚举</b>：同一个字面值会被多个 category 复用 ——
 * {@code REVOKE} 同时表示「撤销语句放行」（TICKET）与「收回权限」（PERMISSION/GRANT），
 * {@code DELETE} 同时用于 GRANT 与 DATASOURCE，{@code UPDATE} 同时用于 DATASOURCE 与 POLICY。
 * 用枚举就得给它们编造不同的常量名（如 {@code REVOKE_PERM}），
 * 而 MyBatis 默认按枚举 {@code name()} 落库，写进 DB 就变成了 {@code "REVOKE_PERM"} ——
 * 与设计文档的字典契约不符。所以这里用<b>字面值即契约</b>的字符串常量。
 *
 * <p><b>检索时必须先看 category 再看 action</b>（{@code REVOKE} 的两种含义）。
 */
public final class AuditAction {

    private AuditAction() {
    }

    // ---- category = LOGIN ----
    /** 登录成功（企微扫码换发令牌成功后写入） */
    public static final String LOGIN = "LOGIN";
    /** 主动登出 */
    public static final String LOGOUT = "LOGOUT";
    /** 登录失败（企微鉴权未通过、令牌过期或失效） */
    public static final String LOGIN_FAIL = "LOGIN_FAIL";

    // ---- category = TICKET ----
    /** 提交工单（DRAFT → PENDING） */
    public static final String SUBMIT = "SUBMIT";
    /** 修正后重新提审（FAILED → PENDING，审批计数重置） */
    public static final String RESUBMIT = "RESUBMIT";
    /** 审批通过（某人通过，等全部通过才转态） */
    public static final String APPROVE = "APPROVE";
    /** 审批驳回（PENDING → REJECTED，终态） */
    public static final String REJECT = "REJECT";
    /** 审批人被跳过（因他人驳回而终止，无需本人操作） */
    public static final String SKIP = "SKIP";
    /** 取消工单（PENDING/APPROVED → CANCELED） */
    public static final String CANCEL = "CANCEL";
    /** 开始执行（APPROVED → EXECUTING） */
    public static final String EXECUTE = "EXECUTE";
    /** 执行成功（EXECUTING → SUCCESS） */
    public static final String EXEC_SUCCESS = "EXEC_SUCCESS";
    /** 执行失败（EXECUTING → FAILED，含断点与错误信息） */
    public static final String EXEC_FAIL = "EXEC_FAIL";
    /** 撤销语句放行（状态不变，但放行资格失效） */
    public static final String REVOKE = "REVOKE";

    // ---- category = PERMISSION / GRANT ----
    /** 授予角色 / 新增或调整库表授权 */
    public static final String GRANT = "GRANT";
    /** 收回角色 / 收回库表授权 */
    public static final String REVOKE_PERMISSION = "REVOKE";
    /** 角色定义变更（改权限点、锁定、描述） */
    public static final String ROLE_UPDATE = "ROLE_UPDATE";
    /** 删除授权记录 */
    public static final String DELETE = "DELETE";

    // ---- category = DATASOURCE ----
    /** 登记数据源 */
    public static final String CREATE = "CREATE";
    /** 修改数据源配置 */
    public static final String UPDATE = "UPDATE";
    /** 删除数据源 */
    public static final String DELETE_DATASOURCE = "DELETE";
    /** 启用 / 停用数据源 */
    public static final String STATUS_CHANGE = "STATUS_CHANGE";
    /** 变更安全分级（L1↔L2↔L3） */
    public static final String TIER_CHANGE = "TIER_CHANGE";
    /** 开关语句放行名单 */
    public static final String WHITELIST_TOGGLE = "WHITELIST_TOGGLE";
    /** 轮换数据源凭证 */
    public static final String CRED_ROTATE = "CRED_ROTATE";
    /** 停用数据源凭证 */
    public static final String CRED_DISABLE = "CRED_DISABLE";
    /** 指标台账：发布版本（manual / 级联 follow） */
    public static final String METRIC_PUBLISH = "METRIC_PUBLISH";
    /** 指标台账：回滚（本变体 / 级联回拨 rollback-cascade） */
    public static final String METRIC_ROLLBACK = "METRIC_ROLLBACK";
    /** 指标台账：废弃变体（会签通过钩子） */
    public static final String METRIC_DEPRECATE = "METRIC_DEPRECATE";
    /** 指标台账：删除指标（软删，会签通过钩子） */
    public static final String METRIC_DELETE = "METRIC_DELETE";

    // ---- category = POLICY ----
    /** 修改审批矩阵某一行 */
    public static final String UPDATE_POLICY = "UPDATE";
    /** 启用审批矩阵某一行 */
    public static final String ENABLE = "ENABLE";
    /** 停用审批矩阵某一行 */
    public static final String DISABLE = "DISABLE";

    // ---- category = AUDITOR ----
    /** 添加候选审核人 */
    public static final String ADD = "ADD";
    /** 移除候选审核人 */
    public static final String REMOVE = "REMOVE";

    /** 字面值 → 中文描述（供审计页与日志展示） */
    private static final Map<String, String> DESCRIPTIONS = new LinkedHashMap<>();

    static {
        DESCRIPTIONS.put(LOGIN, "登录成功");
        DESCRIPTIONS.put(LOGOUT, "主动登出");
        DESCRIPTIONS.put(LOGIN_FAIL, "登录失败");
        DESCRIPTIONS.put(SUBMIT, "提交工单");
        DESCRIPTIONS.put(RESUBMIT, "修正后重新提审");
        DESCRIPTIONS.put(APPROVE, "审批通过");
        DESCRIPTIONS.put(REJECT, "审批驳回");
        DESCRIPTIONS.put(SKIP, "审批人被跳过");
        DESCRIPTIONS.put(CANCEL, "取消工单");
        DESCRIPTIONS.put(EXECUTE, "开始执行");
        DESCRIPTIONS.put(EXEC_SUCCESS, "执行成功");
        DESCRIPTIONS.put(EXEC_FAIL, "执行失败");
        DESCRIPTIONS.put(REVOKE, "撤销语句放行 / 收回权限");
        DESCRIPTIONS.put(GRANT, "授予");
        DESCRIPTIONS.put(ROLE_UPDATE, "角色定义变更");
        DESCRIPTIONS.put(DELETE, "删除");
        DESCRIPTIONS.put(CREATE, "登记");
        DESCRIPTIONS.put(UPDATE, "修改");
        DESCRIPTIONS.put(STATUS_CHANGE, "启停状态变更");
        DESCRIPTIONS.put(TIER_CHANGE, "分级变更");
        DESCRIPTIONS.put(WHITELIST_TOGGLE, "放行名单开关");
        DESCRIPTIONS.put(CRED_ROTATE, "凭证轮换");
        DESCRIPTIONS.put(CRED_DISABLE, "凭证停用");
        DESCRIPTIONS.put(METRIC_PUBLISH, "指标发布");
        DESCRIPTIONS.put(METRIC_ROLLBACK, "指标回滚");
        DESCRIPTIONS.put(METRIC_DEPRECATE, "指标废弃");
        DESCRIPTIONS.put(METRIC_DELETE, "指标删除");
        DESCRIPTIONS.put(ENABLE, "启用");
        DESCRIPTIONS.put(DISABLE, "停用");
        DESCRIPTIONS.put(ADD, "添加");
        DESCRIPTIONS.put(REMOVE, "移除");
    }

    /** 取中文描述，未登记的字面值原样返回 */
    public static String describe(String action) {
        return DESCRIPTIONS.getOrDefault(action, action);
    }
}
