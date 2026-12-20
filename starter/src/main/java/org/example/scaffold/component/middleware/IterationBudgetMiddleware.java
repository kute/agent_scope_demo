package org.example.scaffold.component.middleware;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.ResilienceProperties;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * 轮次预算中间件：剩余迭代次数低于阈值时，仅在当次推理输入末尾追加一条临时提醒。
 *
 * <p>提醒消息只存在于本次 {@link #onReasoning} 的输入副本中，不会写入 AgentState 或
 * 会话消息表；提醒文案由 {@code demo.agent.resilience.iteration-budget-reminder} 配置。
 */
@Slf4j
@Component
public class IterationBudgetMiddleware
        implements MiddlewareBase, MiddlewareExtension, Ordered {

    /** 临时提醒消息的名称，便于在模型输入日志中识别。 */
    public static final String REMINDER_NAME = "iteration-budget-reminder";

    private final ResilienceProperties properties;

    public IterationBudgetMiddleware(ResilienceProperties properties) {
        this.properties = properties;
    }

    @Override
    public int getOrder() {
        return 350;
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
    public Flux<AgentEvent> onReasoning(
            Agent agent,
            RuntimeContext ctx,
            ReasoningInput input,
            Function<ReasoningInput, Flux<AgentEvent>> next) {
        int threshold = properties.getIterationBudgetWarnRemaining();
        if (!properties.isEnabled() || threshold <= 0 || properties.getIterationBudgetReminder().isBlank()) {
            return next.apply(input);
        }
        int maxIters = resolveMaxIters(agent);
        int currentIter = resolveCurrentIter(agent, ctx);
        int remaining = maxIters - currentIter;
        if (maxIters <= 0 || remaining < 0 || remaining > threshold) {
            return next.apply(input);
        }

        List<Msg> messages = new ArrayList<>(input.messages());
        messages.add(Msg.builder()
                .role(MsgRole.USER)
                .name(REMINDER_NAME)
                .textContent(properties.getIterationBudgetReminder())
                .metadata(Map.of("synthetic", true))
                .build());
        log.debug("[resilience] 注入轮次预算提醒：runId={}，currentIter={}，maxIters={}，remaining={}",
                ctx.get(RuntimeContextKeys.RUN_ID), currentIter, maxIters, remaining);
        return next.apply(new ReasoningInput(messages, input.tools(), input.options()));
    }

    /** 从具体 Agent 读取最大迭代次数；无法识别时返回 0（不注入）。 */
    private static int resolveMaxIters(Agent agent) {
        if (agent instanceof HarnessAgent harnessAgent) {
            return harnessAgent.getMaxIters();
        }
        if (agent instanceof io.agentscope.core.ReActAgent reactAgent) {
            return reactAgent.getMaxIters();
        }
        return 0;
    }

    /** 读取当前迭代轮次，优先 RuntimeContext 显式值，其次 AgentState。 */
    private static int resolveCurrentIter(Agent agent, RuntimeContext ctx) {
        Object override = ctx.get("demo.agent.currentIter");
        if (override instanceof Number number) {
            return number.intValue();
        }
        try {
            AgentState state = agent.getAgentState();
            return state == null ? 0 : state.getCurIter();
        } catch (Exception e) {
            return 0;
        }
    }
}
