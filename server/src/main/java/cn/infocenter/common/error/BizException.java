package cn.infocenter.common.error;

/**
 * 业务异常：由全局异常处理器翻译成统一响应体。
 *
 * <p>用于表达「可预期的业务失败」（无权限、状态非法、规则不满足），
 * 与「不可预期的系统异常」（走 {@code Exception} 分支，返回 50000）区分开。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMsg());
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String msg) {
        super(msg);
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String msg, Throwable cause) {
        super(msg, cause);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    /** 业务异常一律视为「已处理」，不需要打 ERROR 堆栈 */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
