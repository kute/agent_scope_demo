package org.example.scaffold.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.common.web.ApiErrorResponse;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.properties.AuthProperties;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux 最小鉴权过滤器：保护非公开路径，认证通过后把 {@link RequestIdentity} 写入请求属性。
 *
 * <p>顺序在 {@link TraceFilter} 之后执行，确保 401 响应体携带同一 {@code traceId}。
 * 过滤器只创建于 {@code demo.auth.enabled=true}；公开路径白名单默认包含健康检查，
 * 认证失败统一返回 {@code 401 {code: "AUTH_REQUIRED", message, traceId}}。
 */
@Slf4j
public class AuthWebFilter implements WebFilter, Ordered {

    /** 已认证身份在 {@code ServerWebExchange} 属性中的 key。 */
    public static final String IDENTITY_ATTRIBUTE = AuthWebFilter.class.getName() + ".identity";

    /** 位于 TraceFilter 之后、业务处理之前。 */
    private static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 20;

    private final IdentityProvider identityProvider;
    private final ObjectMapper objectMapper;
    private final AuthProperties properties;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 创建鉴权过滤器。
     *
     * @param identityProvider 身份认证 SPI
     * @param objectMapper     JSON 序列化器
     * @param properties       鉴权配置（读取公开路径白名单）
     */
    public AuthWebFilter(
            IdentityProvider identityProvider,
            ObjectMapper objectMapper,
            AuthProperties properties) {
        this.identityProvider = identityProvider;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (isPublicPath(path)) {
            return chain.filter(exchange);
        }
        Mono<RequestIdentity> authentication = identityProvider.authenticate(exchange)
                .onErrorResume(error -> {
                    // 认证组件异常按未认证处理，不向调用方泄露内部错误；只记录错误类型与 traceId。
                    log.warn("[auth] 身份认证组件异常 traceId={} error={}",
                            TraceFilter.attribute(exchange), error.getClass().getSimpleName());
                    return Mono.empty();
                });
        return authentication
                .flatMap(identity -> {
                    exchange.getAttributes().put(IDENTITY_ATTRIBUTE, identity);
                    return chain.filter(exchange).thenReturn(Boolean.TRUE);
                })
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("[auth] 请求认证失败 traceId={} method={} path={}",
                            TraceFilter.attribute(exchange),
                            exchange.getRequest().getMethod().name(),
                            path);
                    return writeUnauthorized(exchange).thenReturn(Boolean.FALSE);
                }))
                .then();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    /**
     * 读取当前请求的已认证身份。
     *
     * @param exchange WebFlux 请求上下文
     * @return 已认证时返回身份，否则为空
     */
    public static Optional<RequestIdentity> identity(ServerWebExchange exchange) {
        Object value = exchange.getAttribute(IDENTITY_ATTRIBUTE);
        return value instanceof RequestIdentity identity ? Optional.of(identity) : Optional.empty();
    }

    /** 判断路径是否命中公开白名单（支持 Ant 模式）。 */
    private boolean isPublicPath(String path) {
        if (path == null) {
            return false;
        }
        for (String pattern : properties.getPublicPaths()) {
            if (pattern != null && !pattern.isBlank() && pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    /** 写出统一 401 JSON 错误响应。 */
    private Mono<Void> writeUnauthorized(ServerWebExchange exchange) {
        String traceId = TraceFilter.attribute(exchange);
        ApiErrorResponse body = ApiErrorResponse.of(
                ApiErrorCodes.AUTH_REQUIRED, "未提供有效的身份凭据", traceId);
        byte[] payload;
        try {
            payload = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化鉴权错误响应失败", e);
        }
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(
                Mono.just(response.bufferFactory().wrap(payload)));
    }
}
