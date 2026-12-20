package org.example.scaffold.controller.chat;

import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.auth.AuthWebFilter;
import org.example.scaffold.auth.RequestIdentity;
import org.example.scaffold.chat.session.ChatSessionService;
import org.example.scaffold.controller.chat.dto.CreateSessionResponse;
import org.example.scaffold.controller.chat.dto.SessionListResponse;
import org.example.scaffold.controller.chat.dto.SessionSummaryResponse;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.properties.RunProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 会话管理 API（WebFlux）：列表、新建与删除，供聊天页面使用。
 *
 * <p>接口列表：
 * <ul>
 *   <li>{@code GET /api/chat/sessions}：分页列出会话（按最近活跃时间倒序）；</li>
 *   <li>{@code POST /api/chat/sessions}：分配新会话标识（201）；</li>
 *   <li>{@code DELETE /api/chat/sessions/{sessionId}}：删除会话（204）。</li>
 * </ul>
 *
 * <p>约定：
 * <ul>
 *   <li>当前用户优先取 {@link AuthWebFilter} 写入请求属性的 {@link RequestIdentity}；鉴权关闭时使用
 *       {@code demo.run.default-user-id}；</li>
 *   <li>控制器只做 HTTP 协议转换与参数格式校验，所有 JDBC 阻塞调用统一调度到
 *       {@link Schedulers#boundedElastic()}；</li>
 *   <li>日志只输出 sessionId / traceId 等低敏标识，不输出会话标题与消息正文。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/chat")
@Slf4j
public class ChatSessionController {

    /** 列表默认分页大小。 */
    private static final int DEFAULT_LIMIT = 50;

    private final ChatSessionService chatSessionService;
    private final RunProperties runProperties;

    /**
     * 创建会话管理控制器。
     *
     * @param chatSessionService 会话业务服务
     * @param runProperties      run 配置（读取未启用鉴权时的默认用户）
     */
    public ChatSessionController(
            ChatSessionService chatSessionService, RunProperties runProperties) {
        if (chatSessionService == null || runProperties == null) {
            throw new IllegalArgumentException("ChatSessionController 依赖不能为空");
        }
        this.chatSessionService = chatSessionService;
        this.runProperties = runProperties;
    }

    /** 分页列出会话：默认 50 条，上限 100 条。 */
    @GetMapping("/sessions")
    public Mono<SessionListResponse> list(
            @RequestParam(value = "limit", required = false) String limit,
            @RequestParam(value = "offset", required = false) String offset,
            ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        int resolvedLimit = parseLimit(limit);
        long resolvedOffset = parseOffset(offset);
        return blocking(() -> {
            ChatSessionService.SessionPage page =
                    chatSessionService.list(userId, resolvedLimit, resolvedOffset);
            List<SessionSummaryResponse> items = page.items().stream()
                    .map(SessionSummaryResponse::from)
                    .toList();
            return new SessionListResponse(items, page.hasMore());
        });
    }

    /** 分配新会话标识：会话在首次创建 run 时落库。 */
    @PostMapping("/sessions")
    public Mono<ResponseEntity<CreateSessionResponse>> create(ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        String traceId = TraceFilter.attribute(exchange);
        return blocking(() -> {
            ChatSessionService.CreatedSession created = chatSessionService.create(userId);
            log.info("[session] HTTP 新建会话：sessionId={}，traceId={}",
                    created.sessionId(), traceId);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(CreateSessionResponse.from(created));
        });
    }

    /** 删除会话：会话不存在或非本人返回 404，仍有活跃 run 返回 409。 */
    @DeleteMapping("/sessions/{sessionId}")
    public Mono<ResponseEntity<Void>> delete(
            @PathVariable String sessionId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        String traceId = TraceFilter.attribute(exchange);
        return blocking(() -> {
            chatSessionService.delete(userId, sessionId);
            log.info("[session] HTTP 删除会话：sessionId={}，traceId={}", sessionId, traceId);
            return ResponseEntity.noContent().<Void>build();
        });
    }

    /** 读取当前请求用户标识：鉴权开启时取认证身份，关闭时使用配置的本地默认用户。 */
    private String currentUserId(ServerWebExchange exchange) {
        return AuthWebFilter.identity(exchange)
                .map(RequestIdentity::userId)
                .orElseGet(runProperties::getDefaultUserId);
    }

    /** 解析分页大小参数：缺省 50，非整数返回 400，范围由业务服务校验。 */
    private static int parseLimit(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LIMIT;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("limit 必须为 1..100 的整数");
        }
    }

    /** 解析分页偏移参数：缺省 0，非整数或负数返回 400。 */
    private static long parseOffset(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        long offset;
        try {
            offset = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("offset 必须为非负整数");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset 必须为非负整数");
        }
        return offset;
    }

    /** 把阻塞的业务调用调度到有界弹性线程池，避免阻塞 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
