package org.example.scaffold.component.compaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.state.AgentState;
import java.util.List;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/**
 * 压缩观察中间件测试：有效摘要缓存、空摘要保留上一份摘要、异常不影响主流程。
 */
class CompactionObservationMiddlewareTest {

    @Test
    void shouldCacheCleanedSummaryAfterCompletion() {
        CompactionProperties properties = new CompactionProperties();
        CompactionObservationMiddleware middleware = new CompactionObservationMiddleware(properties);
        AgentState state = AgentState.builder()
                .sessionId("s-1")
                .userId("u-1")
                .summary("摘要：  <summary>最终摘要</summary>")
                .build();
        Agent agent = mock(Agent.class);
        when(agent.getAgentState()).thenReturn(state);
        RuntimeContext context = RuntimeContext.builder()
                .sessionId("s-1")
                .userId("u-1")
                .put(RuntimeContextKeys.RUN_ID, "run-1")
                .build();

        middleware.onAgent(agent, context, new AgentInput(List.of()), input -> Flux.empty())
                .collectList().block();

        assertEquals("最终摘要", context.get(CompactionObservationMiddleware.CTX_PREVIOUS_SUMMARY));
    }

    @Test
    void shouldKeepPreviousSummaryWhenCleanedSummaryEmpty() {
        CompactionObservationMiddleware middleware =
                new CompactionObservationMiddleware(new CompactionProperties());
        AgentState state = AgentState.builder()
                .sessionId("s-1")
                .userId("u-1")
                .summary("摘要：   ")
                .build();
        Agent agent = mock(Agent.class);
        when(agent.getAgentState()).thenReturn(state);
        RuntimeContext context = RuntimeContext.builder()
                .sessionId("s-1")
                .userId("u-1")
                .put(CompactionObservationMiddleware.CTX_PREVIOUS_SUMMARY, "上一份摘要")
                .build();

        middleware.onAgent(agent, context, new AgentInput(List.of()), input -> Flux.empty())
                .collectList().block();

        assertEquals("上一份摘要", context.get(CompactionObservationMiddleware.CTX_PREVIOUS_SUMMARY));
    }

    @Test
    void shouldDegradeWhenAgentStateUnavailable() {
        CompactionObservationMiddleware middleware =
                new CompactionObservationMiddleware(new CompactionProperties());
        Agent agent = mock(Agent.class);
        when(agent.getAgentState()).thenThrow(new IllegalStateException("state unavailable"));
        RuntimeContext context = RuntimeContext.builder()
                .sessionId("s-1")
                .userId("u-1")
                .build();

        middleware.onAgent(agent, context, new AgentInput(List.of()), input -> Flux.empty())
                .collectList().block();

        assertNull(context.get(CompactionObservationMiddleware.CTX_PREVIOUS_SUMMARY));
    }
}
