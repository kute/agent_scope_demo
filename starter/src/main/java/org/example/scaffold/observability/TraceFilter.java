package org.example.scaffold.observability;

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.logging.LogContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux TraceId 过滤器：解析/生成 TraceId 与 SpanId，写入请求属性、响应头、Reactor Context 与 MDC。
 *
 * <p>TraceId 解析优先级由 {@link TraceIds} 统一维护。响应头统一回写 {@code X-Trace-Id}，
 * 后续 Controller/Service 可从 {@link #attribute(ServerWebExchange)} 读取。
 * MDC 字段（traceId/spanId）供 log4j2.properties 日志格式统一输出。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@ConditionalOnProperty(
        prefix = "demo.observability.trace",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class TraceFilter implements WebFilter {

    /** Exchange 属性名。 */
    public static final String ATTRIBUTE = TraceFilter.class.getName() + ".traceId";

    /** SpanId Exchange 属性名。 */
    public static final String SPAN_ATTRIBUTE = TraceFilter.class.getName() + ".spanId";

    /** Reactor Context key。 */
    public static final String CONTEXT_KEY = "traceId";

    /** SpanId Reactor Context key。 */
    public static final String SPAN_CONTEXT_KEY = "spanId";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String traceId = TraceIds.resolve(name -> exchange.getRequest().getHeaders().getFirst(name));
        String spanId = TraceIds.randomSpanId();
        exchange.getAttributes().put(ATTRIBUTE, traceId);
        exchange.getAttributes().put(SPAN_ATTRIBUTE, spanId);
        exchange.getResponse().getHeaders().set(TraceIds.TRACE_ID_HEADER, traceId);
        String path = exchange.getRequest().getPath().value();
        String method = exchange.getRequest().getMethod().name();
        Map<String, String> mdcFields = new LinkedHashMap<>();
        mdcFields.put(LogContext.TRACE_ID, traceId);
        mdcFields.put(LogContext.SPAN_ID, spanId);
        return Mono.defer(() -> {
            LogContext.Scope scope = LogContext.open(mdcFields);
            return chain.filter(exchange)
                    .contextWrite(ctx -> ctx.put(CONTEXT_KEY, traceId).put(SPAN_CONTEXT_KEY, spanId))
                    .doFinally(signal -> {
                        log.debug("[trace] 请求结束 traceId={} spanId={} method={} path={} signal={}",
                                traceId, spanId, method, path, signal);
                        scope.close();
                    });
        });
    }

    /**
     * 读取当前请求的 TraceId；不存在时返回空字符串。
     *
     * @param exchange WebFlux 请求上下文
     * @return TraceId
     */
    public static String attribute(ServerWebExchange exchange) {
        Object value = exchange.getAttribute(ATTRIBUTE);
        return value instanceof String text ? text : "";
    }

    /**
     * 读取当前请求的 SpanId；不存在时返回空字符串。
     *
     * @param exchange WebFlux 请求上下文
     * @return SpanId
     */
    public static String spanAttribute(ServerWebExchange exchange) {
        Object value = exchange.getAttribute(SPAN_ATTRIBUTE);
        return value instanceof String text ? text : "";
    }
}
