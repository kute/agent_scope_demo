package org.example.scaffold.common.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

/**
 * 统一错误响应体：{@code {code, message, traceId}}，必要时附带 {@code details}。
 *
 * <p>{@code traceId} 与请求响应头 {@code X-Trace-Id} 保持一致，便于日志关联；
 * {@code details} 为空时不序列化，保持基础错误体结构稳定。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiErrorResponse(
        String code,
        String message,
        String traceId,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Object> details) {

    /**
     * 构造不含扩展明细的错误响应。
     *
     * @param code    稳定业务错误码
     * @param message 安全错误信息
     * @param traceId 链路追踪标识，可为空
     * @return 错误响应体
     */
    public static ApiErrorResponse of(String code, String message, String traceId) {
        return new ApiErrorResponse(code, message, traceId == null ? "" : traceId, null);
    }

    /**
     * 构造可能带扩展明细的错误响应。
     *
     * @param code    稳定业务错误码
     * @param message 安全错误信息
     * @param traceId 链路追踪标识，可为空
     * @param details 扩展明细，空集合时折叠为 {@code null}
     * @return 错误响应体
     */
    public static ApiErrorResponse of(
            String code, String message, String traceId, Map<String, Object> details) {
        Map<String, Object> normalized =
                details == null || details.isEmpty() ? null : details;
        return new ApiErrorResponse(code, message, traceId == null ? "" : traceId, normalized);
    }
}
