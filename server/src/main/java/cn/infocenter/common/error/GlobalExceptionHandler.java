package cn.infocenter.common.error;

import cn.infocenter.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 全局异常处理器 —— 把所有异常收敛成 {@link ApiResponse} 统一结构。
 *
 * <p>对外：HTTP 状态码按错误码语义给出（401/403/409/422/429/500），响应体固定
 * {@code {code,msg,data}}。客户端适配器只认 {@code code == 0}。
 *
 * <p>对内：500 级别打完整堆栈；业务异常只打 warn（{@link BizException} 已关闭栈填充）。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Object>> handleBiz(BizException ex, HttpServletRequest req) {
        ErrorCode ec = ex.getErrorCode();
        log.warn("业务异常 [{}] {} {} -> {}", ec.getCode(), req.getMethod(), req.getRequestURI(), ex.getMessage());
        // 带 data 的业务异常（如成本熔断的 confirmToken）必须把 data 透传出去，
        // 否则客户端拿不到继续所需的凭据，只能重复收到同一个失败。
        if (ex.getData() != null) {
            return ResponseEntity.status(ec.getHttpStatus()).body(ApiResponse.fail(ec, ex.getMessage(), ex.getData()));
        }
        return ResponseEntity.status(ec.getHttpStatus()).body(ApiResponse.fail(ec, ex.getMessage()));
    }

    /** @Valid 校验失败：body 级字段错误 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Map<String, String>>> handleInvalid(
            MethodArgumentNotValidException ex, HttpServletRequest req) {
        Map<String, String> details = new LinkedHashMap<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            details.putIfAbsent(fe.getField(), fe.getDefaultMessage());
        }
        ex.getBindingResult().getGlobalErrors()
                .forEach(ge -> details.putIfAbsent(ge.getObjectName(), ge.getDefaultMessage()));
        String msg = details.values().stream().findFirst().orElse(ErrorCode.INVALID_PARAM.getMsg());
        log.warn("参数校验失败 {} {} -> {}", req.getMethod(), req.getRequestURI(), details);
        return ResponseEntity.status(ErrorCode.INVALID_PARAM.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.INVALID_PARAM, msg, details));
    }

    /** @Validated 校验失败：方法参数级约束 */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Map<String, String>>> handleConstraint(
            ConstraintViolationException ex, HttpServletRequest req) {
        Map<String, String> details = new LinkedHashMap<>();
        for (ConstraintViolation<?> cv : ex.getConstraintViolations()) {
            details.putIfAbsent(String.valueOf(cv.getPropertyPath()), cv.getMessage());
        }
        String msg = details.values().stream().findFirst().orElse(ErrorCode.INVALID_PARAM.getMsg());
        log.warn("参数约束失败 {} {} -> {}", req.getMethod(), req.getRequestURI(), details);
        return ResponseEntity.status(ErrorCode.INVALID_PARAM.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.INVALID_PARAM, msg, details));
    }

    /** 缺少必填请求参数 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(
            MissingServletRequestParameterException ex, HttpServletRequest req) {
        String msg = "缺少必填参数：" + ex.getParameterName();
        log.warn("{} {} -> {}", req.getMethod(), req.getRequestURI(), msg);
        return ResponseEntity.status(ErrorCode.INVALID_PARAM.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.INVALID_PARAM, msg));
    }

    /** 参数类型不匹配 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest req) {
        String msg = "参数类型不正确：" + ex.getName();
        log.warn("{} {} -> {}", req.getMethod(), req.getRequestURI(), msg);
        return ResponseEntity.status(ErrorCode.INVALID_PARAM.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.INVALID_PARAM, msg));
    }

    /** 请求体不可读（JSON 格式错误等） */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadable(
            HttpMessageNotReadableException ex, HttpServletRequest req) {
        log.warn("请求体解析失败 {} {} -> {}", req.getMethod(), req.getRequestURI(), ex.getMessage());
        return ResponseEntity.status(ErrorCode.INVALID_PARAM.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.INVALID_PARAM, "请求体格式不正确"));
    }

    /** 路由不存在 */
    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception ex, HttpServletRequest req) {
        log.warn("接口不存在 {} {}", req.getMethod(), req.getRequestURI());
        return ResponseEntity.status(ErrorCode.NOT_FOUND.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.NOT_FOUND, "接口不存在：" + req.getRequestURI()));
    }

    /** 方法不支持 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest req) {
        log.warn("方法不支持 {} {}", req.getMethod(), req.getRequestURI());
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.fail(ErrorCode.NOT_FOUND, "不支持的请求方法：" + ex.getMethod()));
    }

    /** 兜底：任何未被上面捕获的异常 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex, HttpServletRequest req) {
        log.error("未捕获异常 {} {}", req.getMethod(), req.getRequestURI(), ex);
        // 不把内部异常细节暴露给客户端
        return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.getHttpStatus())
                .body(ApiResponse.fail(ErrorCode.INTERNAL_ERROR));
    }

    /** 便于日志与排障：把约束异常按字段聚合成一行文本 */
    static String joinViolations(ConstraintViolationException ex) {
        return ex.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .collect(Collectors.joining("; "));
    }
}
