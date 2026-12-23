package org.example.scaffold.rag;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.RetrieveConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.RagProperties;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * RAG 自动检索中间件：在每次 Agent 调用前按最新用户输入检索知识并注入临时上下文消息。
 *
 * <p>检索失败不阻塞主流程，仅记录告警并沿用原始输入。
 */
@Slf4j
public class RagAutoRetrieveMiddleware implements MiddlewareBase {

    /** 单条检索片段最大注入字符数，避免上下文过长。 */
    private static final int MAX_SNIPPET_CHARS = 1200;

    private final Knowledge knowledge;
    private final RetrieveConfig retrieveConfig;

    /**
     * 创建自动检索中间件。
     *
     * @param knowledge 知识库
     * @param properties RAG 配置
     */
    public RagAutoRetrieveMiddleware(Knowledge knowledge, RagProperties properties) {
        this.knowledge = knowledge;
        this.retrieveConfig = RagToolExtension.retrieveConfig(properties);
    }

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext context,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        String query = latestUserText(input.msgs());
        if (query == null || query.isBlank()) {
            return next.apply(input);
        }
        return knowledge.retrieve(query, retrieveConfig)
                // 只捕获检索阶段的异常并降级重试一次；下游 Agent 执行异常必须原样透传，
                // 否则 onErrorResume 会把同一轮输入再次交给 next，造成重复模型调用与副作用。
                .onErrorResume(error -> {
                    log.warn("[rag] 自动检索失败，沿用原始输入：error={}",
                            error.getClass().getSimpleName());
                    return Mono.just(List.of());
                })
                .defaultIfEmpty(List.of())
                .flatMapMany(docs -> {
                    if (docs == null || docs.isEmpty()) {
                        return next.apply(input);
                    }
                    List<Msg> messages = new ArrayList<>(input.msgs().size() + 1);
                    messages.add(Msg.builder()
                            .role(MsgRole.SYSTEM)
                            .name("rag_context")
                            .textContent(formatContext(docs))
                            .metadata(java.util.Map.of(Msg.METADATA_SYNTHETIC, true))
                            .build());
                    messages.addAll(input.msgs());
                    return next.apply(new AgentInput(messages));
                });
    }

    /** 提取最新一条用户消息文本。 */
    static String latestUserText(List<Msg> messages) {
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

    /** 把检索结果格式化为临时上下文。 */
    static String formatContext(List<Document> docs) {
        StringBuilder builder = new StringBuilder("以下是与用户问题相关的知识库检索结果，请结合问题参考：\n");
        for (Document doc : docs) {
            String text = doc.getMetadata() == null ? "" : doc.getMetadata().getContentText();
            if (text == null || text.isBlank()) {
                continue;
            }
            String snippet = text.length() > MAX_SNIPPET_CHARS
                    ? text.substring(0, MAX_SNIPPET_CHARS) + "…"
                    : text;
            String docId = doc.getMetadata().getDocId();
            builder.append("- [").append(docId == null ? "unknown" : docId).append("] ")
                    .append(snippet).append('\n');
        }
        return builder.toString();
    }
}
