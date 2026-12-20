package org.example.scaffold.controller.identity;

import java.util.List;
import org.example.scaffold.auth.AuthWebFilter;
import org.example.scaffold.auth.RequestIdentity;
import org.example.scaffold.controller.identity.dto.MeResponse;
import org.example.scaffold.properties.RunProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 当前用户信息 API：聊天页面用它展示当前身份，并判断是否需要提示输入 API Key。
 *
 * <p>接口列表：
 * <ul>
 *   <li>{@code GET /api/me}：返回当前用户标识、角色与是否已认证。</li>
 * </ul>
 *
 * <p>约定：鉴权开启且未提供有效凭据时，由 {@link AuthWebFilter} 直接返回 401，本接口不会执行；
 * 鉴权关闭时返回 {@code demo.run.default-user-id}，且 {@code authenticated=false}。
 */
@RestController
public class IdentityController {

    private final RunProperties runProperties;

    /**
     * 创建当前用户信息控制器。
     *
     * @param runProperties run 配置（读取未启用鉴权时的默认用户）
     */
    public IdentityController(RunProperties runProperties) {
        if (runProperties == null) {
            throw new IllegalArgumentException("IdentityController 依赖不能为空");
        }
        this.runProperties = runProperties;
    }

    /** 查询当前用户信息。 */
    @GetMapping("/api/me")
    public Mono<MeResponse> me(ServerWebExchange exchange) {
        return Mono.just(AuthWebFilter.identity(exchange)
                .map(IdentityController::toResponse)
                .orElseGet(() -> new MeResponse(
                        runProperties.getDefaultUserId(), List.of(), false)));
    }

    /** 已认证身份转换为响应体，角色按字典序输出以保证稳定。 */
    private static MeResponse toResponse(RequestIdentity identity) {
        List<String> roles = identity.roles().stream().sorted().toList();
        return new MeResponse(identity.userId(), roles, true);
    }
}
