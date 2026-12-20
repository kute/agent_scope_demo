package org.example.scaffold.observability;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux TraceId 过滤器：解析/生成 TraceId，写入请求属性、响应头与 Reactor Context。
 *
 * <p>TraceId 解析优先级由 {@link TraceIds} 统一维护。响应头统一回写 {@code X-Trace-Id}，
 * 后续 Controller/Service 可从 {@link #attribute(ServerWebExchange)} 读取。
 */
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

    /** Reactor Context key。 */
    public static final String CONTEXT_KEY = "traceId";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String traceId = TraceIds.resolve(name -> exchange.getRequest().getHeaders().getFirst(name));
        exchange.getAttributes().put(ATTRIBUTE, traceId);
        exchange.getResponse().getHeaders().set(TraceIds.TRACE_ID_HEADER, traceId);
        String path = exchange.getRequest().getPath().value();
        String method = exchange.getRequest().getMethod().name();
        return chain.filter(exchange)
                .contextWrite(ctx -> ctx.put(CONTEXT_KEY, traceId))
                .doFinally(signal -> org.slf4j.LoggerFactory.getLogger(TraceFilter.class)
                        .debug("[trace] 请求结束 traceId={} method={} path={} signal={}",
                                traceId, method, path, signal));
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
}
