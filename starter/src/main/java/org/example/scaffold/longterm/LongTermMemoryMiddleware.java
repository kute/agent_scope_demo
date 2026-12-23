package org.example.scaffold.longterm;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.memory.LongTermMemory;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.LongTermMemoryProperties;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 长期记忆中间件：调用前按当前用户检索记忆并注入临时上下文，调用结束后记录本轮问答。
 *
 * <p>是否检索/记录由 {@code demo.agent.long-term-memory.mode} 控制；远端调用失败只记录告警，
 * 不影响主流程。
 */
@Slf4j
public class LongTermMemoryMiddleware implements MiddlewareBase {

    private final LongTermMemoryProvider provider;
    private final LongTermMemoryProperties properties;

    /**
     * 创建长期记忆中间件。
     *
     * @param provider   长期记忆提供方
     * @param properties 长期记忆配置
     */
    public LongTermMemoryMiddleware(
            LongTermMemoryProvider provider, LongTermMemoryProperties properties) {
        this.provider = provider;
        this.properties = properties;
    }

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext context,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return next.apply(input);
        }
        LongTermMemory memory = provider.forUser(userId);
        String mode = properties.getMode() == null ? "both" : properties.getMode();
        boolean retrieve = !"record".equals(mode);
        boolean record = !"retrieve".equals(mode);
        String userText = latestUserText(input.msgs());
        Mono<AgentInput> prepared = retrieve && userText != null && !userText.isBlank()
                ? retrieveContext(memory, input, userText)
                        .onErrorResume(error -> {
                            log.warn("[mem0] 记忆检索失败，沿用原始输入：error={}",
                                    error.getClass().getSimpleName());
                            return Mono.just(input);
                        })
                : Mono.just(input);
        return prepared.flatMapMany(agentInput -> {
            if (!record || userText == null || userText.isBlank()) {
                return next.apply(agentInput);
            }
            StringBuilder reply = new StringBuilder();
            return next.apply(agentInput)
                    .doOnNext(event -> {
                        if (event instanceof TextBlockDeltaEvent delta && delta.getDelta() != null) {
                            reply.append(delta.getDelta());
                        }
                    })
                    .doOnComplete(() -> record(memory, userText, reply.toString()));
        });
    }

    private Mono<AgentInput> retrieveContext(
            LongTermMemory memory, AgentInput input, String query) {
        Msg queryMsg = Msg.builder().role(MsgRole.USER).textContent(query).build();
        return memory.retrieve(queryMsg)
                .timeout(properties.getTimeout())
                .map(text -> text == null ? "" : text.trim())
                .defaultIfEmpty("")
                .map(text -> {
                    if (text.isBlank()) {
                        return input;
                    }
                    List<Msg> messages = new ArrayList<>(input.msgs().size() + 1);
                    messages.add(Msg.builder()
                            .role(MsgRole.SYSTEM)
                            .name("long_term_memory")
                            .textContent("以下是关于当前用户的长期记忆，请结合问题参考：\n" + text)
                            .metadata(Map.of(Msg.METADATA_SYNTHETIC, true))
                            .build());
                    messages.addAll(input.msgs());
                    return new AgentInput(messages);
                });
    }

    private void record(LongTermMemory memory, String userText, String reply) {
        if (reply == null || reply.isBlank()) {
            return;
        }
        List<Msg> conversation = List.of(
                Msg.builder().role(MsgRole.USER).textContent(userText).build(),
                Msg.builder().role(MsgRole.ASSISTANT).textContent(reply).build());
        Mono<Void> recording = memory.record(conversation)
                .timeout(properties.getTimeout())
                .onErrorResume(error -> {
                    log.warn("[mem0] 记忆写入失败：error={}", error.getClass().getSimpleName());
                    return Mono.empty();
                });
        if (properties.isAsyncRecord()) {
            recording.subscribeOn(Schedulers.boundedElastic()).subscribe();
        } else {
            recording.subscribeOn(Schedulers.boundedElastic()).block(Duration.ofSeconds(5));
        }
    }

    private static String latestUserText(List<Msg> messages) {
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg msg = messages.get(i);
            if (msg != null && msg.getRole() == MsgRole.USER) {
                return msg.getTextContent();
            }
        }
        return null;
    }
}
