package org.example.scaffold.controller.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.auth.AuthWebFilter;
import org.example.scaffold.auth.RequestIdentity;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.run.ChatRunService;
import org.example.scaffold.chat.sse.RunSseService;
import org.example.scaffold.controller.chat.dto.CancelRunResponse;
import org.example.scaffold.controller.chat.dto.ConfirmDecisionRequest;
import org.example.scaffold.controller.chat.dto.CreateRunRequest;
import org.example.scaffold.controller.chat.dto.ExternalExecutionResultRequest;
import org.example.scaffold.controller.chat.dto.PendingExternalExecutionsResponse;
import org.example.scaffold.controller.chat.dto.RequestToolRequest;
import org.example.scaffold.controller.chat.dto.MessageItemResponse;
import org.example.scaffold.controller.chat.dto.MessagePageResponse;
import org.example.scaffold.controller.chat.dto.PendingConfirmationsResponse;
import org.example.scaffold.controller.chat.dto.RunCreatedResponse;
import org.example.scaffold.controller.chat.dto.RunResponse;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.contract.AgentConfirmation;
import org.example.scaffold.runtime.contract.AgentExternalExecutionResult;
import org.example.scaffold.runtime.contract.AgentRequestTool;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 异步聊天 Run API（WebFlux）：创建、查询、SSE 订阅、取消与会话历史消息。
 *
 * <p>接口列表：
 * <ul>
 *   <li>{@code POST /api/chat/runs}：创建 run 或幂等返回已有 run（202 / 200）；</li>
 *   <li>{@code GET /api/chat/runs/{runId}}：查询 run 状态与结果引用；</li>
 *   <li>{@code GET /api/chat/runs/{runId}/stream}：SSE 订阅、断线续流与终态兜底；</li>
 *   <li>{@code POST /api/chat/runs/{runId}/cancel}：显式取消 run（202 已受理 / 200 已终态）；</li>
 *   <li>{@code GET /api/chat/sessions/{sessionId}/messages}：历史消息游标分页。</li>
 * </ul>
 *
 * <p>约定：
 * <ul>
 *   <li>当前用户优先取 {@link AuthWebFilter} 写入请求属性的 {@link RequestIdentity}；鉴权关闭时使用
 *       {@code demo.run.default-user-id}；</li>
 *   <li>控制器只做 HTTP 协议转换与参数格式校验；所有 JDBC/事件日志阻塞调用统一调度到
 *       {@link Schedulers#boundedElastic()}，禁止占用 Netty 事件循环；</li>
 *   <li>日志只输出 runId/sessionId/traceId 等低敏标识，禁止输出用户输入、模型输出与事件载荷；</li>
 *   <li>SSE 流开始前的参数、归属、游标错误由全局异常处理器返回普通 JSON 错误体。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/chat")
@Slf4j
public class ChatRunController {

    private final ChatRunService chatRunService;
    private final RunSseService runSseService;
    private final RunProperties runProperties;
    private final ObjectMapper objectMapper;

    /**
     * 创建聊天 Run 控制器。
     *
     * @param chatRunService run 业务服务
     * @param runSseService  SSE 订阅服务
     * @param runProperties  run 配置（读取未启用鉴权时的默认用户）
     * @param objectMapper   JSON 序列化器（解析用量摘要）
     */
    public ChatRunController(
            ChatRunService chatRunService,
            RunSseService runSseService,
            RunProperties runProperties,
            ObjectMapper objectMapper) {
        if (chatRunService == null
                || runSseService == null
                || runProperties == null
                || objectMapper == null) {
            throw new IllegalArgumentException("ChatRunController 依赖不能为空");
        }
        this.chatRunService = chatRunService;
        this.runSseService = runSseService;
        this.runProperties = runProperties;
        this.objectMapper = objectMapper;
    }

    /** 创建 run：新建返回 202，幂等命中返回 200。 */
    @PostMapping("/runs")
    public Mono<ResponseEntity<RunCreatedResponse>> create(
            @Valid @RequestBody CreateRunRequest request, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        String traceId = TraceFilter.attribute(exchange);
        log.info("[run] HTTP 创建 run：sessionId={}，traceId={}", request.sessionId(), traceId);
        return blocking(() -> {
                    ChatRunService.CreateOutcome outcome = chatRunService.createRun(
                            userId,
                            request.sessionId(),
                            request.input(),
                            request.idempotencyKey(),
                            traceId,
                            request.attachmentIds(),
                            toConfirmations(request.confirmations()),
                            toRequestTools(request.requestTools()),
                            toExternalExecutions(request.externalExecutions()));
                    log.info("[run] HTTP 创建完成：runId={}，sessionId={}，created={}，status={}，traceId={}",
                            outcome.run().runId(),
                            outcome.run().sessionId(),
                            outcome.created(),
                            outcome.run().status(),
                            traceId);
                    HttpStatus status = outcome.created() ? HttpStatus.ACCEPTED : HttpStatus.OK;
                    return ResponseEntity.status(status).body(RunCreatedResponse.from(outcome.run()));
                });
    }

    /** 查询 run 状态与结果引用。 */
    @GetMapping("/runs/{runId}")
    public Mono<RunResponse> get(
            @PathVariable String runId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        return blocking(() -> RunResponse.from(
                chatRunService.getRun(runId, userId), objectMapper));
    }

    /** SSE 订阅 run 事件流：支持 Last-Event-ID 请求头与 lastEventId 查询参数续流。 */
    @GetMapping(value = "/runs/{runId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Mono<ResponseEntity<Flux<ServerSentEvent<RunEvent>>>> stream(
            @PathVariable String runId,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventIdHeader,
            @RequestParam(value = "lastEventId", required = false) String lastEventIdQuery,
            ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        String traceId = TraceFilter.attribute(exchange);
        log.info("[sse] HTTP 订阅事件流：runId={}，traceId={}", runId, traceId);
        return blocking(() -> runSseService.stream(
                        userId, runId, lastEventIdHeader, lastEventIdQuery))
                .map(flux -> ResponseEntity.ok()
                        .cacheControl(CacheControl.noCache())
                        .header("X-Accel-Buffering", "no")
                        .contentType(MediaType.TEXT_EVENT_STREAM)
                        .body(flux));
    }

    /** 显式取消 run：RUNNING 已写入取消标记返回 202，已终态或排队中直接取消返回 200。 */
    @PostMapping("/runs/{runId}/cancel")
    public Mono<ResponseEntity<CancelRunResponse>> cancel(
            @PathVariable String runId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        String traceId = TraceFilter.attribute(exchange);
        log.info("[run] HTTP 取消 run：runId={}，traceId={}", runId, traceId);
        return blocking(() -> {
                    ChatRunService.CancelOutcome outcome = chatRunService.cancelRun(runId, userId);
                    HttpStatus status =
                            outcome.accepted() ? HttpStatus.ACCEPTED : HttpStatus.OK;
                    return ResponseEntity.status(status)
                            .body(CancelRunResponse.from(outcome.run(), outcome.accepted()));
                });
    }

    /** 查询会话历史消息（游标分页，默认 20 条，上限 100 条）。 */
    @GetMapping("/sessions/{sessionId}/messages")
    public Mono<MessagePageResponse> listMessages(
            @PathVariable String sessionId,
            @RequestParam(value = "before", required = false) String before,
            @RequestParam(value = "limit", required = false) String limit,
            ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        int resolvedLimit = parseLimit(limit);
        return blocking(() -> {
                    ChatRunService.MessagePage page =
                            chatRunService.listMessages(userId, sessionId, before, resolvedLimit);
                    List<MessageItemResponse> items =
                            page.items().stream().map(MessageItemResponse::from).toList();
                    return new MessagePageResponse(items, page.nextBefore());
                });
    }

    /** 查询会话中等待人工确认的工具调用（页面刷新后还原确认卡片）。 */
    @GetMapping("/sessions/{sessionId}/pending-confirmations")
    public Mono<PendingConfirmationsResponse> pendingConfirmations(
            @PathVariable String sessionId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        return blocking(() -> new PendingConfirmationsResponse(
                sessionId, chatRunService.listPendingConfirmations(userId, sessionId)));
    }

    /** 查询会话中等待外部执行的工具调用（外部执行工具暂停后还原卡片）。 */
    @GetMapping("/sessions/{sessionId}/pending-external-executions")
    public Mono<PendingExternalExecutionsResponse> pendingExternalExecutions(
            @PathVariable String sessionId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        return blocking(() -> chatRunService.listPendingExternalExecutions(userId, sessionId));
    }

    /** 读取当前请求用户标识：鉴权开启时取认证身份，关闭时使用配置的本地默认用户。 */
    private String currentUserId(ServerWebExchange exchange) {
        return AuthWebFilter.identity(exchange)
                .map(RequestIdentity::userId)
                .orElseGet(runProperties::getDefaultUserId);
    }

    /** 把请求体中的确认决定转换为运行时契约；空列表保持为空。 */
    private static List<AgentConfirmation> toConfirmations(List<ConfirmDecisionRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        return requests.stream()
                .map(item -> {
                    if (item == null) {
                        throw new IllegalArgumentException("确认决定不能为空");
                    }
                    return new AgentConfirmation(
                            item.toolCallId(), Boolean.TRUE.equals(item.confirmed()), item.reason());
                })
                .toList();
    }

    /** 把请求体中的请求级工具转换为运行时契约。 */
    private static List<AgentRequestTool> toRequestTools(List<RequestToolRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        return requests.stream()
                .map(item -> {
                    if (item == null) {
                        throw new IllegalArgumentException("请求级工具定义不能为空");
                    }
                    return new AgentRequestTool(
                            item.name(), item.description(), item.parameters());
                })
                .toList();
    }

    /** 把请求体中的外部执行结果转换为运行时契约。 */
    private static List<AgentExternalExecutionResult> toExternalExecutions(
            List<ExternalExecutionResultRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        return requests.stream()
                .map(item -> {
                    if (item == null) {
                        throw new IllegalArgumentException("外部执行结果不能为空");
                    }
                    return new AgentExternalExecutionResult(
                            item.toolCallId(),
                            item.name(),
                            item.output(),
                            item.success() == null || item.success());
                })
                .toList();
    }

    /** 解析分页大小参数：缺省 20，非整数返回 400，范围由业务服务校验。 */
    private static int parseLimit(String raw) {
        if (raw == null || raw.isBlank()) {
            return 20;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("limit 必须为 1..100 的整数");
        }
    }

    /** 把阻塞的业务/事件日志调用调度到有界弹性线程池，避免阻塞 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
