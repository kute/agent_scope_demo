package org.example.scaffold.common.exception;

import java.util.Collections;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 业务异常：携带稳定的业务码、HTTP 状态码、可读错误信息与可选扩展明细。
 *
 * <p>由 {@code GlobalExceptionHandler} 统一转换为 {@code {code, message, traceId}} 错误响应；
 * {@code message} 必须是面向调用方的安全文案，不包含堆栈、密钥或用户正文。
 */
public class ApiException extends RuntimeException {

    private final String code;
    private final HttpStatus status;
    private final Map<String, Object> details;

    /**
     * 创建业务异常（无扩展明细）。
     *
     * @param code    稳定业务错误码，例如 {@code RUN_NOT_FOUND}
     * @param status  HTTP 状态码
     * @param message 安全错误信息
     */
    public ApiException(String code, HttpStatus status, String message) {
        this(code, status, message, null, null);
    }

    /**
     * 创建业务异常（带扩展明细）。
     *
     * @param code    稳定业务错误码
     * @param status  HTTP 状态码
     * @param message 安全错误信息
     * @param details 扩展明细，可为空；仅用于补充定位信息，禁止放入敏感数据
     */
    public ApiException(
            String code, HttpStatus status, String message, Map<String, Object> details) {
        this(code, status, message, details, null);
    }

    /**
     * 创建业务异常（保留底层原因，仅用于服务端日志）。
     *
     * @param code    稳定业务错误码
     * @param status  HTTP 状态码
     * @param message 安全错误信息
     * @param cause   底层异常，可为空
     */
    public ApiException(String code, HttpStatus status, String message, Throwable cause) {
        this(code, status, message, null, cause);
    }

    private ApiException(
            String code,
            HttpStatus status,
            String message,
            Map<String, Object> details,
            Throwable cause) {
        super(message, cause);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("业务错误码不能为空");
        }
        if (status == null) {
            throw new IllegalArgumentException("HTTP 状态码不能为空");
        }
        this.code = code;
        this.status = status;
        this.details = details == null || details.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(details);
    }

    /** 稳定业务错误码。 */
    public String getCode() {
        return code;
    }

    /** HTTP 状态码。 */
    public HttpStatus getStatus() {
        return status;
    }

    /** 扩展明细；无明细时为空 Map。 */
    public Map<String, Object> getDetails() {
        return details;
    }
}
