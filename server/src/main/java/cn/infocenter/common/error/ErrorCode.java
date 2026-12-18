package cn.infocenter.common.error;

import org.springframework.http.HttpStatus;

/**
 * 全局错误码字典。
 *
 * <p>编码规则：{@code HTTP 状态 × 100 + 序号}
 * <ul>
 *   <li>401xx —— 认证失败（令牌缺失 / 无效 / 过期 / 已吊销）</li>
 *   <li>403xx —— 授权失败（无权限点 / 未授权数据源 / 版本过低）</li>
 *   <li>409xx —— 状态冲突（资源不存在 / 状态机非法流转）</li>
 *   <li>422xx —— 语义校验失败（参数格式 / 业务规则 / 高危拦截）</li>
 *   <li>429xx —— 限流</li>
 *   <li>500xx —— 服务端内部错误</li>
 * </ul>
 *
 * <p>约定：{@code code == 0} 恒为成功。
 */
public enum ErrorCode {

    OK(0, "ok", HttpStatus.OK),

    // ---------------- 401 认证 ----------------
    /** 未携带令牌 / 令牌格式非法 */
    TOKEN_MISSING(40101, "未登录或缺少访问令牌", HttpStatus.UNAUTHORIZED),
    /** 令牌签名不合法 / 已过期 */
    TOKEN_INVALID(40102, "登录状态已失效，请重新登录", HttpStatus.UNAUTHORIZED),
    /** 用户被禁用 / 离职，登录态立即作废 */
    USER_DISABLED(40103, "账号已被禁用，请联系管理员", HttpStatus.UNAUTHORIZED),
    /** 刷新令牌无效或已过期，需重新扫码 */
    REFRESH_TOKEN_INVALID(40104, "登录状态已过期，请重新扫码登录", HttpStatus.UNAUTHORIZED),
    /** 账号或密码错误（不区分「用户不存在」与「密码错」，避免账号枚举） */
    LOGIN_FAILED(40105, "用户名或密码错误", HttpStatus.UNAUTHORIZED),

    // ---------------- 403 授权 ----------------
    /** 缺少所需功能权限点 */
    PERM_DENIED(40301, "没有该操作的权限", HttpStatus.FORBIDDEN),
    /** 对该数据源无授权 */
    DATASOURCE_DENIED(40302, "没有该数据源的访问权限", HttpStatus.FORBIDDEN),
    /** 角色不允许该操作（如提交人 ≠ 审核人） */
    ROLE_DENIED(40303, "当前角色不允许该操作", HttpStatus.FORBIDDEN),
    /** 客户端版本低于最低要求 */
    CLIENT_VERSION_TOO_LOW(40304, "客户端版本过低，请升级后再登录", HttpStatus.FORBIDDEN),

    // ---------------- 409 冲突 ----------------
    /** 目标资源不存在 */
    NOT_FOUND(40901, "资源不存在", HttpStatus.NOT_FOUND),
    /** 状态机非法流转 / 重复操作 */
    STATE_CONFLICT(40902, "当前状态不允许该操作", HttpStatus.CONFLICT),
    /** 指标草稿审核中冻结（V25 契约 §3.2：存在 PENDING 的 METRIC 工单引用该草稿；驳回后自动解锁） */
    DRAFT_LOCKED(40911, "该草稿正在审核中，暂不可编辑", HttpStatus.CONFLICT),
    /** 乐观校验冲突（指标台账：提交时所见状态与当前库内状态不一致，级联期扩展到级联计划比对） */
    OPTIMISTIC_CONFLICT(40912, "提交时台账状态已变化，请刷新后重试", HttpStatus.CONFLICT),

    // ---------------- 422 语义校验 ----------------
    /** 参数格式校验失败 */
    INVALID_PARAM(42201, "参数校验失败", HttpStatus.UNPROCESSABLE_ENTITY),
    /** 业务规则不满足 */
    RULE_VIOLATION(42202, "操作不满足业务规则", HttpStatus.UNPROCESSABLE_ENTITY),
    /** 高危操作被服务端拦截 */
    HIGH_RISK_BLOCKED(42203, "高危操作已被拦截", HttpStatus.UNPROCESSABLE_ENTITY),

    // ---------------- 429 限流 ----------------
    TOO_MANY_REQUESTS(42901, "请求过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS),

    // ---------------- 500 服务端 ----------------
    INTERNAL_ERROR(50000, "服务端内部错误", HttpStatus.INTERNAL_SERVER_ERROR);

    private final int code;
    private final String msg;
    private final HttpStatus httpStatus;

    ErrorCode(int code, String msg, HttpStatus httpStatus) {
        this.code = code;
        this.msg = msg;
        this.httpStatus = httpStatus;
    }

    public int getCode() {
        return code;
    }

    public String getMsg() {
        return msg;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    /** 供 {@code @ResponseStatus} 之外的场景按错误码取 HTTP 状态 */
    public static HttpStatus httpStatusOf(int code) {
        for (ErrorCode e : values()) {
            if (e.code == code) {
                return e.httpStatus;
            }
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
