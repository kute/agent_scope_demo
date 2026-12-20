package org.example.scaffold.controller.chat;

import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.auth.AuthWebFilter;
import org.example.scaffold.auth.RequestIdentity;
import org.example.scaffold.controller.chat.dto.PermissionLevelResponse;
import org.example.scaffold.controller.chat.dto.UpdatePermissionLevelRequest;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.permission.ChatPermissionLevel;
import org.example.scaffold.permission.SessionPermissionService;
import org.example.scaffold.properties.RunProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 会话权限档位 API（WebFlux）：读取与切换聊天页的「默认询问 / 无需询问 / 完全访问」。
 *
 * <p>接口列表：
 * <ul>
 *   <li>{@code GET /api/chat/sessions/{sessionId}/permission-level}：当前档位与全部可选档位；</li>
 *   <li>{@code PUT /api/chat/sessions/{sessionId}/permission-level}：切换档位（会话级持久化，下一次 run 生效）。</li>
 * </ul>
 *
 * <p>约定：
 * <ul>
 *   <li>档位只影响**之后**的工具调用；会话里已经处于待确认（ASKING）状态的调用仍需用户显式允许或拒绝；</li>
 *   <li>档位不合法时抛 {@link IllegalArgumentException}，由全局异常处理映射为 400；</li>
 *   <li>阻塞的 JDBC 调用统一调度到 {@link Schedulers#boundedElastic()}。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/chat/sessions")
@Slf4j
public class ChatPermissionController {

    private final SessionPermissionService sessionPermissionService;
    private final RunProperties runProperties;

    /**
     * 创建权限档位控制器。
     *
     * @param sessionPermissionService 会话权限档位服务
     * @param runProperties            run 配置（读取未启用鉴权时的默认用户）
     */
    public ChatPermissionController(
            SessionPermissionService sessionPermissionService, RunProperties runProperties) {
        if (sessionPermissionService == null || runProperties == null) {
            throw new IllegalArgumentException("ChatPermissionController 依赖不能为空");
        }
        this.sessionPermissionService = sessionPermissionService;
        this.runProperties = runProperties;
    }

    /** 读取会话当前权限档位与全部可选档位。 */
    @GetMapping("/{sessionId}/permission-level")
    public Mono<PermissionLevelResponse> current(
            @PathVariable String sessionId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        return blocking(() -> {
            ChatPermissionLevel level = sessionPermissionService.current(userId, sessionId);
            return PermissionLevelResponse.of(sessionId, level);
        });
    }

    /** 切换会话权限档位：重写权限规则并持久化档位，下一次 run 生效。 */
    @PutMapping("/{sessionId}/permission-level")
    public Mono<PermissionLevelResponse> update(
            @PathVariable String sessionId,
            @RequestBody UpdatePermissionLevelRequest request,
            ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        String traceId = TraceFilter.attribute(exchange);
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        ChatPermissionLevel level = ChatPermissionLevel.from(request.level());
        return blocking(() -> {
            ChatPermissionLevel applied = sessionPermissionService.update(userId, sessionId, level);
            log.info("[permission] HTTP 切换权限档位：sessionId={}，level={}，traceId={}",
                    sessionId, applied.value(), traceId);
            return PermissionLevelResponse.of(sessionId, applied);
        });
    }

    /** 读取当前请求用户标识：鉴权开启时取认证身份，关闭时使用配置的本地默认用户。 */
    private String currentUserId(ServerWebExchange exchange) {
        return AuthWebFilter.identity(exchange)
                .map(RequestIdentity::userId)
                .orElseGet(runProperties::getDefaultUserId);
    }

    /** 把阻塞的业务调用调度到有界弹性线程池，避免阻塞 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
