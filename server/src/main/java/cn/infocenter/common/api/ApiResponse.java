package cn.infocenter.common.api;

import cn.infocenter.common.error.ErrorCode;

/**
 * 全局统一响应体。
 *
 * <p>约定（与 client/src/mock/api.ts 的契约配套）：
 * <ul>
 *   <li>{@code code == 0} 表示成功，{@code data} 为业务数据；</li>
 *   <li>{@code code != 0} 表示失败，{@code msg} 为可直接展示的中文提示；</li>
 *   <li>失败时 {@code data} 可携带结构化补充信息（如字段级校验明细），允许为 null。</li>
 * </ul>
 *
 * <p><b>客户端约定</b>：HTTP 层由客户端适配器统一拆包 —— {@code code == 0} 时以 {@code data}
 * 的 Promise resolve 业务方法，否则以 {@code msg} reject。业务代码拿不到 {@code code}。
 *
 * @param <T> 业务数据类型
 */
public record ApiResponse<T>(int code, String msg, T data) {

    /** 成功，无业务数据 */
    public static <T> ApiResponse<T> ok() {
        return new ApiResponse<>(ErrorCode.OK.getCode(), ErrorCode.OK.getMsg(), null);
    }

    /** 成功，带业务数据 */
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(ErrorCode.OK.getCode(), ErrorCode.OK.getMsg(), data);
    }

    /** 失败，使用错误码默认文案 */
    public static <T> ApiResponse<T> fail(ErrorCode errorCode) {
        return new ApiResponse<>(errorCode.getCode(), errorCode.getMsg(), null);
    }

    /** 失败，使用错误码默认文案，但覆盖提示文案 */
    public static <T> ApiResponse<T> fail(ErrorCode errorCode, String msg) {
        return new ApiResponse<>(errorCode.getCode(), msg, null);
    }

    /** 失败，携带结构化补充信息 */
    public static <T> ApiResponse<T> fail(ErrorCode errorCode, String msg, T data) {
        return new ApiResponse<>(errorCode.getCode(), msg, data);
    }
}
