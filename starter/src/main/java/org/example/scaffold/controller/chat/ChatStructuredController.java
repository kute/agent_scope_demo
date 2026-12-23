package org.example.scaffold.controller.chat;

import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.auth.AuthWebFilter;
import org.example.scaffold.auth.RequestIdentity;
import org.example.scaffold.chat.run.StructuredOutputService;
import org.example.scaffold.controller.chat.dto.StructuredOutputRequest;
import org.example.scaffold.controller.chat.dto.StructuredOutputResponse;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.properties.RunProperties;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 结构化输出 HTTP 接口（WebFlux）：按 JSON Schema 约束模型输出并返回解析后的结构化数据。
 *
 * <p>接口 {@code POST /api/chat/structured}，同步语义，不进入异步 run 队列与 SSE；
 * 用户身份解析与聊天 API 一致，阻塞调用统一调度到 boundedElastic。
 */
@RestController
@RequestMapping("/api/chat")
@Slf4j
public class ChatStructuredController {

    private final StructuredOutputService structuredOutputService;
    private final RunProperties runProperties;

    /**
     * 创建结构化输出控制器。
     *
     * @param structuredOutputService 结构化输出服务
     * @param runProperties run 配置（读取默认用户）
     */
    public ChatStructuredController(
            StructuredOutputService structuredOutputService, RunProperties runProperties) {
        this.structuredOutputService = structuredOutputService;
        this.runProperties = runProperties;
    }

    /**
     * 执行结构化输出。
     *
     * @param request 请求体
     * @param exchange WebFlux 交换上下文
     * @return 结构化结果
     */
    @PostMapping("/structured")
    public Mono<StructuredOutputResponse> structured(
            @Valid @RequestBody StructuredOutputRequest request, ServerWebExchange exchange) {
        String userId = AuthWebFilter.identity(exchange)
                .map(RequestIdentity::userId)
                .orElseGet(runProperties::getDefaultUserId);
        String traceId = TraceFilter.attribute(exchange);
        log.info("[structured] HTTP 结构化请求：sessionId={}，traceId={}",
                request.sessionId(), traceId);
        return Mono.fromCallable(() -> StructuredOutputResponse.from(
                        structuredOutputService.execute(
                                userId,
                                request.sessionId(),
                                request.input(),
                                request.schema(),
                                traceId)))
                .subscribeOn(Schedulers.boundedElastic());
    }
}
