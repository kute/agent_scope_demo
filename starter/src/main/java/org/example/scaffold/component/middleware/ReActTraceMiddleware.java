package org.example.scaffold.component.middleware;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ToolSchema;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.runtime.ReActTraceCollector;
import org.example.scaffold.runtime.contract.AgentContextItem;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * ReAct 过程追踪中间件：把「提示词注入」与「历史消息注入」过程采集到侧通道，供聊天页折叠展示。
 *
 * <p>采集点：
 * <ul>
 *   <li>{@link #onSystemPrompt}：拿到最终系统提示词（含各中间件改写后的结果），作为提示词注入事件；</li>
 *   <li>{@link #onModelCall}：拿到本次调用真正送入模型的消息列表与工具清单，作为上下文注入事件，
 *       页面据此区分「系统提示词 / 历史消息 / 本轮输入」以及本次可用的工具。</li>
 * </ul>
 *
 * <p>本中间件只读不改：既不改写提示词，也不改写消息列表，更不往 SDK 事件流里插入事件，
 * 所有追踪事件写入 {@link ReActTraceCollector}，由运行时在映射 SDK 事件前排出。
 *
 * <p>注意：事件正文包含系统提示词与历史消息，属于敏感内容，只允许透出到已鉴权的 SSE 流，
 * 禁止写入应用日志。
 */
@Slf4j
@Component
public class ReActTraceMiddleware implements MiddlewareBase, MiddlewareExtension, Ordered {

    /** 单条消息预览的最大字符数，超出部分截断，避免超大工具结果撑爆事件日志。 */
    public static final int MAX_ITEM_CHARS = 4000;

    /** 排序值：比审计中间件（100）靠内，确保能看到其他中间件改写后的最终提示词。 */
    private static final int ORDER = 90;

    private final ReActTraceCollector collector;

    /**
     * 创建追踪中间件。
     *
     * @param collector 侧通道收集器
     */
    public ReActTraceMiddleware(ReActTraceCollector collector) {
        this.collector = collector;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public int order() {
        return getOrder();
    }

    @Override
    public MiddlewareBase middleware() {
        return this;
    }

    /** 钩子：采集最终系统提示词，不做任何改写。 */
    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String systemPrompt) {
        String runId = runId(ctx);
        if (runId != null && systemPrompt != null && !systemPrompt.isBlank()) {
            collector.publish(runId, new AgentRuntimeEvent.Prompt(
                    runId, "system_prompt", truncate(systemPrompt)));
        }
        return Mono.just(systemPrompt);
    }

    /** 钩子：采集本次模型调用的注入消息与工具清单，不改写输入。 */
    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext ctx,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        String runId = runId(ctx);
        if (runId != null) {
            try {
                collector.publish(runId, buildContextEvent(runId, input));
            } catch (RuntimeException e) {
                // 追踪失败不能影响主链路，只记录异常类型。
                log.warn("[trace] 采集上下文注入失败：runId={}，error={}",
                        runId, e.getClass().getSimpleName());
            }
        }
        return next.apply(input);
    }

    /** 构建上下文注入事件：消息摘要 + 工具名称列表。 */
    private AgentRuntimeEvent.Context buildContextEvent(String runId, ModelCallInput input) {
        List<Msg> messages = input.messages() == null ? List.of() : input.messages();
        List<AgentContextItem> items = new ArrayList<>(messages.size());
        int lastIndex = messages.size() - 1;
        for (int i = 0; i < messages.size(); i++) {
            Msg msg = messages.get(i);
            String role = msg.getRole() == null ? "UNKNOWN" : msg.getRole().name();
            String text = truncate(msg.getTextContent());
            // 最后一条消息视为本轮最新输入，其余按历史消息展示。
            items.add(new AgentContextItem(role, text, i == lastIndex));
        }
        List<String> toolNames = new ArrayList<>();
        if (input.tools() != null) {
            for (ToolSchema schema : input.tools()) {
                if (schema != null && schema.getName() != null) {
                    toolNames.add(schema.getName());
                }
            }
        }
        return new AgentRuntimeEvent.Context(
                runId, collector.nextCallIndex(runId), items, List.copyOf(toolNames));
    }

    /** 从运行时上下文读取 runId；缺失时返回 null（不追踪）。 */
    private static String runId(RuntimeContext ctx) {
        if (ctx == null) {
            return null;
        }
        String runId = ctx.get(RuntimeContextKeys.RUN_ID);
        return runId == null || runId.isBlank() ? null : runId;
    }

    /** 截断超长文本，避免单条消息占满事件日志。 */
    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_ITEM_CHARS) {
            return text;
        }
        return text.substring(0, MAX_ITEM_CHARS) + "…（已截断，共 " + text.length() + " 字符）";
    }
}
