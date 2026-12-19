package org.example.scaffold.component.middleware;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AllToolsDeniedEvent;
import io.agentscope.core.event.RequestStopEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import java.util.function.Function;
import reactor.core.publisher.Flux;

/**
 * 自定义中间件：当一轮推理中的所有工具调用都被用户拒绝时，立即终止 Agent 循环。
 *
 * <p>背景：在 HITL（Human-in-the-Loop）流程里，权限系统返回 ASK，用户可以选择拒绝。
 * 默认行为是：Agent 继续下一轮推理，模型只看到 “Permission denied by user” 的工具结果，
 * 往往会继续尝试别的工具或给出无意义的回复。
 *
 * <p>本中间件在 {@code onActing} 钩子中监听 {@link AllToolsDeniedEvent}：
 * 一旦发现“本轮所有工具都被拒绝”，就在原事件之后追加一个 {@link RequestStopEvent}，
 * Agent 会停止循环，最终返回的 {@code Msg.getGenerateReason()} 为
 * {@link GenerateReason#ALL_TOOLS_DENIED}。
 */
public class StopOnAllDeniedMiddleware implements MiddlewareBase {

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext ctx,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        return next.apply(input).flatMap(event -> {
            if (event instanceof AllToolsDeniedEvent) {
                // 保留原事件（便于前端展示被拒绝的工具调用），并追加停止指令。
                return Flux.just(
                        event,
                        new RequestStopEvent(
                                "所有工具调用均被用户拒绝，提前结束本轮执行",
                                GenerateReason.ALL_TOOLS_DENIED));
            }
            return Flux.just(event);
        });
    }
}
