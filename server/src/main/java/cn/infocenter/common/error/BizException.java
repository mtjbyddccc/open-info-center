package cn.infocenter.common.error;

/**
 * 业务异常：由全局异常处理器翻译成统一响应体。
 *
 * <p>用于表达「可预期的业务失败」（无权限、状态非法、规则不满足），
 * 与「不可预期的系统异常」（走 {@code Exception} 分支，返回 50000）区分开。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    /**
     * 可选的结构化补充数据，随错误响应一起返回（{@code data} 字段）。
     *
     * <p>用于「失败但需要客户端拿到额外信息才能继续」的场景，典型是成本熔断：
     * {@code 42203} 要同时告诉客户端 {@code confirmRequired / estScanRows / confirmToken}，
     * 否则客户端只能重试一次同样的请求、永远拿不到令牌。
     *
     * <p>绝大多数业务异常不带 data（{@code null}），保持响应体精简。
     */
    private final Object data;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMsg());
        this.errorCode = errorCode;
        this.data = null;
    }

    public BizException(ErrorCode errorCode, String msg) {
        super(msg);
        this.errorCode = errorCode;
        this.data = null;
    }

    public BizException(ErrorCode errorCode, String msg, Throwable cause) {
        super(msg, cause);
        this.errorCode = errorCode;
        this.data = null;
    }

    private BizException(ErrorCode errorCode, String msg, Object data) {
        super(msg);
        this.errorCode = errorCode;
        this.data = data;
    }

    /**
     * 附加结构化数据（链式调用，返回新实例以保持不可变）。
     *
     * <pre>{@code throw new BizException(ErrorCode.HIGH_RISK_BLOCKED, "需二次确认")
     *         .withData(Map.of("confirmToken", token));}</pre>
     */
    public BizException withData(Object data) {
        return new BizException(errorCode, getMessage(), data);
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public Object getData() {
        return data;
    }

    /** 业务异常一律视为「已处理」，不需要打 ERROR 堆栈 */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
