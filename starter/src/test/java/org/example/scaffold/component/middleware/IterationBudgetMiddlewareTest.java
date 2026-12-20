package org.example.scaffold.component.middleware;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.example.scaffold.properties.ResilienceProperties;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/**
 * 轮次预算中间件测试：阈值内注入、超阈值不注入、关闭开关与输入不被污染。
 */
class IterationBudgetMiddlewareTest {

    @Test
    void shouldInjectReminderWhenRemainingWithinThreshold() {
        ResilienceProperties properties = new ResilienceProperties();
        IterationBudgetMiddleware middleware = new IterationBudgetMiddleware(properties);
        HarnessAgent agent = mock(HarnessAgent.class);
        when(agent.getMaxIters()).thenReturn(12);

        Msg original = Msg.builder()
                .role(MsgRole.USER)
                .name("user")
                .textContent("原始问题")
                .build();
        ReasoningInput input = new ReasoningInput(List.of(original), List.of(), null);
        RuntimeContext context = RuntimeContext.builder()
                .sessionId("s-1")
                .userId("u-1")
                .put(RuntimeContextKeys.RUN_ID, "run-1")
                .put("demo.agent.currentIter", 8)
                .build();
        AtomicReference<ReasoningInput> captured = new AtomicReference<>();

        middleware.onReasoning(agent, context, input, nextInput -> {
            captured.set(nextInput);
            return Flux.empty();
        }).collectList().block();

        ReasoningInput result = captured.get();
        assertEquals(2, result.messages().size());
        assertEquals("原始问题", result.messages().get(0).getTextContent());
        Msg reminder = result.messages().get(1);
        assertEquals(IterationBudgetMiddleware.REMINDER_NAME, reminder.getName());
        assertEquals(MsgRole.USER, reminder.getRole());
        assertEquals(properties.getIterationBudgetReminder(), reminder.getTextContent());
        assertEquals(1, input.messages().size(), "原始输入不得被修改");
    }

    @Test
    void shouldNotInjectWhenRemainingExceedsThreshold() {
        ResilienceProperties properties = new ResilienceProperties();
        IterationBudgetMiddleware middleware = new IterationBudgetMiddleware(properties);
        HarnessAgent agent = mock(HarnessAgent.class);
        when(agent.getMaxIters()).thenReturn(12);

        ReasoningInput input = new ReasoningInput(
                List.of(Msg.builder().role(MsgRole.USER).textContent("hi").build()), List.of(), null);
        RuntimeContext context = RuntimeContext.builder()
                .put("demo.agent.currentIter", 2)
                .build();
        AtomicReference<ReasoningInput> captured = new AtomicReference<>();

        middleware.onReasoning(agent, context, input, nextInput -> {
            captured.set(nextInput);
            return Flux.empty();
        }).collectList().block();

        assertSame(input, captured.get());
        assertEquals(1, captured.get().messages().size());
    }

    @Test
    void shouldNotInjectWhenThresholdDisabledOrMiddlewareDisabled() {
        ReasoningInput input = new ReasoningInput(
                List.of(Msg.builder().role(MsgRole.USER).textContent("hi").build()), List.of(), null);
        HarnessAgent agent = mock(HarnessAgent.class);
        when(agent.getMaxIters()).thenReturn(12);
        RuntimeContext context = RuntimeContext.builder().put("demo.agent.currentIter", 11).build();

        ResilienceProperties disabledThreshold = new ResilienceProperties();
        disabledThreshold.setIterationBudgetWarnRemaining(0);
        AtomicReference<ReasoningInput> first = new AtomicReference<>();
        new IterationBudgetMiddleware(disabledThreshold)
                .onReasoning(agent, context, input, nextInput -> {
                    first.set(nextInput);
                    return Flux.empty();
                }).collectList().block();
        assertSame(input, first.get());

        ResilienceProperties disabledMiddleware = new ResilienceProperties();
        disabledMiddleware.setEnabled(false);
        AtomicReference<ReasoningInput> second = new AtomicReference<>();
        new IterationBudgetMiddleware(disabledMiddleware)
                .onReasoning(agent, context, input, nextInput -> {
                    second.set(nextInput);
                    return Flux.empty();
                }).collectList().block();
        assertSame(input, second.get());
    }

    @Test
    void shouldNotInjectForUnknownAgentType() {
        ResilienceProperties properties = new ResilienceProperties();
        IterationBudgetMiddleware middleware = new IterationBudgetMiddleware(properties);
        Agent agent = mock(Agent.class);
        ReasoningInput input = new ReasoningInput(List.of(), List.of(), null);
        RuntimeContext context = RuntimeContext.builder().put("demo.agent.currentIter", 0).build();
        AtomicReference<ReasoningInput> captured = new AtomicReference<>();

        middleware.onReasoning(agent, context, input, nextInput -> {
            captured.set(nextInput);
            return Flux.empty();
        }).collectList().block();

        assertSame(input, captured.get());
    }
}
