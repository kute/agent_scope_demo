package org.example.scaffold.component.compaction;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.state.AgentState;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * 压缩观察中间件：在每轮执行结束后读取并清洗 AgentState 摘要，记录摘要是否有效。
 *
 * <p>AgentScope 2.0.5 未暴露“压缩完成”专用中间件钩子，因此这里降级为在 {@link #onAgent}
 * 完成时观察摘要，不修改或阻断主执行流。若压缩产出空摘要，只记录告警并在
 * {@link RuntimeContext} 中保留上一份有效摘要供诊断；不会记录摘要正文，避免泄漏对话内容。
 */
@Slf4j
@Component
public class CompactionObservationMiddleware
        implements MiddlewareBase, MiddlewareExtension, Ordered {

    /** RuntimeContext 中保存上一份有效摘要（已清洗）的 key。 */
    public static final String CTX_PREVIOUS_SUMMARY = "demo.compaction.previousSummary";

    private final CompactionProperties properties;

    public CompactionObservationMiddleware(CompactionProperties properties) {
        this.properties = properties;
    }

    @Override
    public int getOrder() {
        return 400;
    }

    @Override
    public int order() {
        return getOrder();
    }

    @Override
    public MiddlewareBase middleware() {
        return this;
    }

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext ctx,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        return next.apply(input).doOnComplete(() -> observe(agent, ctx));
    }

    /** 观察本次执行后的摘要，仅记录长度与状态；异常时不影响主流程。 */
    private void observe(Agent agent, RuntimeContext ctx) {
        try {
            AgentState state = agent.getAgentState();
            if (state == null) {
                return;
            }
            String raw = state.getSummary();
            String cleaned = SummaryMessageSanitizer.sanitize(raw, properties.getSummaryMaxChars());
            String previous = ctx.get(CTX_PREVIOUS_SUMMARY);
            if (cleaned.isEmpty()) {
                if (raw != null && !raw.isBlank()) {
                    String resolved = SummaryMessageSanitizer.resolve(cleaned, previous,
                            properties.getSummaryMaxChars());
                    log.warn("[compaction][observe] 摘要清洗后为空，回退上一份摘要：runId={}，fallbackChars={}",
                            ctx.get(RuntimeContextKeys.RUN_ID),
                            resolved.length());
                }
                return;
            }
            ctx.put(CTX_PREVIOUS_SUMMARY, cleaned);
            log.debug("[compaction][observe] 摘要有效：runId={}，summaryChars={}，truncated={}",
                    ctx.get(RuntimeContextKeys.RUN_ID),
                    cleaned.length(),
                    raw != null && cleaned.length() < raw.trim().length());
        } catch (Exception e) {
            log.debug("[compaction][observe] 摘要观察降级：{}", e.getMessage());
        }
    }
}
