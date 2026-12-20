package org.example.scaffold.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.common.web.ApiErrorResponse;
import org.example.scaffold.observability.TraceFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * 管理后台鉴权过滤器：保护 {@code /api/admin/**}，登录接口除外。
 *
 * <p>令牌通过请求头 {@code X-Admin-Token} 传递；未配置 {@code demo.admin.password} 时
 * 整个后台不可用（返回 403），避免「忘记配密码就裸奔」。
 *
 * <p>顺序在 {@code AuthWebFilter} 之后，保证与业务鉴权互不影响。
 */
@Slf4j
public class AdminAuthWebFilter implements WebFilter, Ordered {

    /** 管理后台令牌请求头。 */
    public static final String TOKEN_HEADER = "X-Admin-Token";

    /** 受保护路径前缀。 */
    private static final String ADMIN_PREFIX = "/api/admin/";

    /** 免令牌路径。 */
    private static final String LOGIN_PATH = "/api/admin/login";

    /** 免令牌路径：登录态查询（页面初始化时还没有令牌）。 */
    private static final String SESSION_PATH = "/api/admin/session";

    private static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 30;

    private final AdminTokenService tokenService;
    private final ObjectMapper objectMapper;

    /**
     * 创建管理后台鉴权过滤器。
     *
     * @param tokenService 令牌服务
     * @param objectMapper JSON 序列化器
     */
    public AdminAuthWebFilter(AdminTokenService tokenService, ObjectMapper objectMapper) {
        this.tokenService = tokenService;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (path == null
                || !path.startsWith(ADMIN_PREFIX)
                || LOGIN_PATH.equals(path)
                || SESSION_PATH.equals(path)) {
            return chain.filter(exchange);
        }
        if (!tokenService.isConfigured()) {
            return writeError(exchange, HttpStatus.FORBIDDEN, ApiErrorCodes.AUTH_FORBIDDEN,
                    "管理后台未配置密码（demo.admin.password），后台不可用");
        }
        String token = exchange.getRequest().getHeaders().getFirst(TOKEN_HEADER);
        if (!tokenService.validate(token)) {
            log.warn("[admin] 管理后台令牌无效 traceId={} path={}",
                    TraceFilter.attribute(exchange), path);
            return writeError(exchange, HttpStatus.UNAUTHORIZED, ApiErrorCodes.AUTH_REQUIRED,
                    "管理后台登录已失效，请重新登录");
        }
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    /** 写出统一 JSON 错误响应。 */
    private Mono<Void> writeError(
            ServerWebExchange exchange, HttpStatus status, String code, String message) {
        ApiErrorResponse body = ApiErrorResponse.of(code, message, TraceFilter.attribute(exchange));
        byte[] payload;
        try {
            payload = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化管理后台错误响应失败", e);
        }
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(payload)));
    }
}
