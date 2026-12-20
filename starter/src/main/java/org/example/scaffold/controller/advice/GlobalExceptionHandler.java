package org.example.scaffold.controller.advice;

import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.common.web.ApiErrorResponse;
import org.example.scaffold.observability.TraceFilter;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;

/**
 * 全局异常处理器：将控制器与业务层异常统一转换为 {@link ApiErrorResponse}。
 *
 * <p>映射规则：
 * <ul>
 *   <li>{@link ApiException}：保留业务码与 HTTP 状态码，可选透出 {@code details}；</li>
 *   <li>{@link IllegalArgumentException} 与参数校验失败：{@code 400 INVALID_ARGUMENT}；</li>
 *   <li>{@link ResponseStatusException}：保留原状态码，映射为通用业务码；</li>
 *   <li>其他异常：{@code 500 INTERNAL_ERROR}，仅服务端记录堆栈，响应不暴露异常类名与堆栈。</li>
 * </ul>
 *
 * <p>所有响应都携带当前请求的 {@code traceId}，与 {@code X-Trace-Id} 响应头一致。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 处理携带稳定业务码的业务异常。
     *
     * @param e        业务异常
     * @param exchange WebFlux 请求上下文
     * @return 统一错误响应
     */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiErrorResponse> handleApiException(
            ApiException e, ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        HttpStatus status = e.getStatus();
        if (status.is5xxServerError()) {
            log.error("[http] 业务异常 traceId={} status={} code={} message={}",
                    traceId, status.value(), e.getCode(), e.getMessage(), e);
        } else {
            log.warn("[http] 请求被拒绝 traceId={} status={} code={} message={}",
                    traceId, status.value(), e.getCode(), e.getMessage());
        }
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiErrorResponse.of(e.getCode(), e.getMessage(), traceId, e.getDetails()));
    }

    /**
     * 处理业务层显式抛出的非法参数异常。
     *
     * @param e        非法参数异常
     * @param exchange WebFlux 请求上下文
     * @return 400 错误响应
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleIllegalArgument(
            IllegalArgumentException e, ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        String message = hasText(e.getMessage()) ? e.getMessage() : "请求参数不合法";
        log.warn("[http] 参数校验失败 traceId={} message={}", traceId, message);
        return badRequest(message, traceId);
    }

    /**
     * 处理 Bean Validation 校验失败。
     *
     * @param e        校验异常
     * @param exchange WebFlux 请求上下文
     * @return 400 错误响应
     */
    @ExceptionHandler(WebExchangeBindException.class)
    public ResponseEntity<ApiErrorResponse> handleBindException(
            WebExchangeBindException e, ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        FieldError fieldError = e.getFieldError();
        String message = fieldError == null
                ? "请求参数校验失败"
                : "参数 " + fieldError.getField() + " 不合法："
                        + (hasText(fieldError.getDefaultMessage())
                                ? fieldError.getDefaultMessage()
                                : "校验失败");
        log.warn("[http] 请求参数绑定失败 traceId={} message={}", traceId, message);
        return badRequest(message, traceId);
    }

    /**
     * 处理方法级约束校验失败（如 {@code @Validated} 参数）。
     *
     * @param e        约束校验异常
     * @param exchange WebFlux 请求上下文
     * @return 400 错误响应
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolation(
            ConstraintViolationException e, ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        log.warn("[http] 请求约束校验失败 traceId={} message={}", traceId, e.getMessage());
        return badRequest("请求参数校验失败", traceId);
    }

    /**
     * 处理请求体缺失、JSON 解析失败等输入异常。
     *
     * @param e        输入异常
     * @param exchange WebFlux 请求上下文
     * @return 400 错误响应
     */
    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<ApiErrorResponse> handleServerWebInput(
            ServerWebInputException e, ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        log.warn("[http] 请求体或参数解析失败 traceId={} reason={}", traceId, e.getReason());
        return badRequest("请求参数格式不合法", traceId);
    }

    /**
     * 处理显式状态异常：保留原 HTTP 状态码，并映射为通用业务码。
     *
     * @param e        状态异常
     * @param exchange WebFlux 请求上下文
     * @return 对应状态码的错误响应
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiErrorResponse> handleResponseStatus(
            ResponseStatusException e, ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        HttpStatusCode statusCode = e.getStatusCode();
        String message = hasText(e.getReason()) ? e.getReason() : defaultMessage(statusCode);
        String code = codeFor(statusCode);
        log.warn("[http] 请求状态异常 traceId={} status={} code={} message={}",
                traceId, statusCode.value(), code, message);
        return ResponseEntity.status(statusCode)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiErrorResponse.of(code, message, traceId));
    }

    /**
     * 兜底处理未知异常：响应脱敏为 500，仅在日志中保留堆栈。
     *
     * @param e        未知异常
     * @param exchange WebFlux 请求上下文
     * @return 500 错误响应
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(
            Exception e, ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        log.error("[http] 未处理异常 traceId={} path={}",
                traceId, exchange.getRequest().getPath().value(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiErrorResponse.of(
                        ApiErrorCodes.INTERNAL_ERROR, "服务内部错误，请稍后重试", traceId));
    }

    /** 构造 400 错误响应。 */
    private static ResponseEntity<ApiErrorResponse> badRequest(String message, String traceId) {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiErrorResponse.of(ApiErrorCodes.INVALID_ARGUMENT, message, traceId));
    }

    /** 状态码到通用业务码的映射；具体业务接口应主动抛出 {@link ApiException} 携带精确业务码。 */
    private static String codeFor(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> ApiErrorCodes.INVALID_ARGUMENT;
            case 401 -> ApiErrorCodes.AUTH_REQUIRED;
            case 403 -> ApiErrorCodes.AUTH_FORBIDDEN;
            case 404 -> ApiErrorCodes.NOT_FOUND;
            case 409 -> ApiErrorCodes.CONFLICT;
            case 410 -> ApiErrorCodes.EVENT_CURSOR_EXPIRED;
            case 503 -> ApiErrorCodes.RUNTIME_UNAVAILABLE;
            default -> status.is5xxServerError()
                    ? ApiErrorCodes.INTERNAL_ERROR
                    : "HTTP_" + status.value();
        };
    }

    /** 未提供 reason 时按 HTTP 状态生成默认安全文案。 */
    private static String defaultMessage(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "请求参数不合法";
            case 401 -> "需要身份认证";
            case 403 -> "无权访问该资源";
            case 404 -> "资源不存在";
            case 409 -> "资源状态冲突";
            case 410 -> "资源已过期";
            case 503 -> "服务暂不可用";
            default -> status.is5xxServerError() ? "服务内部错误" : "请求处理失败";
        };
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
