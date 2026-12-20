package org.example.scaffold.auth;

import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 身份认证 SPI：从当前请求解析身份，为 API Key 之外的 JWT / OAuth2 Resource Server 预留扩展点。
 *
 * <p>实现约定：
 * <ul>
 *   <li>认证成功返回 {@link RequestIdentity}；</li>
 *   <li>未提供凭据或凭据无效返回 {@link Mono#empty()}，由过滤器统一返回 401；</li>
 *   <li>实现不得记录或回显凭据明文。</li>
 * </ul>
 */
public interface IdentityProvider {

    /**
     * 认证当前 HTTP 请求。
     *
     * @param exchange WebFlux 请求上下文
     * @return 认证成功时的身份；未认证时为空 Mono
     */
    Mono<RequestIdentity> authenticate(ServerWebExchange exchange);
}
