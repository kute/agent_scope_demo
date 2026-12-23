package org.example.scaffold.runtime;

import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.HintBlockEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockEndEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.model.ChatUsage;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;

/**
 * SDK 事件映射器：把 AgentScope 的 {@link AgentEvent} 转成稳定的 {@link AgentRuntimeEvent}。
 *
 * <p>设计原则：
 * <ul>
 *   <li>只暴露稳定字段，不把 SDK 事件类传到上层；</li>
 *   <li>未知事件忽略并记录 debug 日志，避免 SDK 升级新增事件导致主链路中断；</li>
 *   <li>不记录正文内容，日志只包含 runId 与事件类型。</li>
 * </ul>
 *
 * <p>工具耗时与最终正文由 {@code DefaultAgentRuntime} 在运行期补齐：
 * 本映射器不持有状态，可安全复用为单例。
 */
@Slf4j
public class AgentEventMapper {

    /**
     * 映射单个 SDK 事件。
     *
     * @param command 当前执行命令（提供 runId 与 traceId）
     * @param event   SDK 事件
     * @return 稳定事件；无需向上层暴露时返回 {@link Optional#empty()}
     */
    public Optional<AgentRuntimeEvent> map(AgentCommand command, AgentEvent event) {
        String runId = command.runId();

        if (event instanceof AgentStartEvent start) {
            return Optional.of(new AgentRuntimeEvent.Start(runId, start.getSessionId(), command.traceId()));
        }
        if (event instanceof TextBlockDeltaEvent delta) {
            return hasText(delta.getDelta())
                    ? Optional.of(new AgentRuntimeEvent.Content(runId, delta.getDelta()))
                    : Optional.empty();
        }
        if (event instanceof ThinkingBlockDeltaEvent delta) {
            return hasText(delta.getDelta())
                    ? Optional.of(new AgentRuntimeEvent.Thinking(runId, delta.getDelta()))
                    : Optional.empty();
        }
        if (event instanceof ThinkingBlockEndEvent) {
            return Optional.of(new AgentRuntimeEvent.ThinkingEnd(runId));
        }
        if (event instanceof ToolCallStartEvent toolStart) {
            return Optional.of(new AgentRuntimeEvent.ToolStart(
                    runId, toolStart.getToolCallId(), toolStart.getToolCallName()));
        }
        if (event instanceof ToolCallDeltaEvent toolDelta) {
            return hasText(toolDelta.getDelta())
                    ? Optional.of(new AgentRuntimeEvent.ToolArgs(
                            runId,
                            toolDelta.getToolCallId(),
                            toolDelta.getToolCallName(),
                            toolDelta.getDelta()))
                    : Optional.empty();
        }
        if (event instanceof ToolResultTextDeltaEvent resultDelta) {
            return hasText(resultDelta.getDelta())
                    ? Optional.of(new AgentRuntimeEvent.ToolResult(
                            runId,
                            resultDelta.getToolCallId(),
                            resultDelta.getToolCallName(),
                            resultDelta.getDelta()))
                    : Optional.empty();
        }
        if (event instanceof HintBlockEvent hint) {
            return hasText(hint.getHint())
                    ? Optional.of(new AgentRuntimeEvent.Prompt(
                            runId,
                            hint.getHintSource() == null ? "hint" : hint.getHintSource(),
                            hint.getHint()))
                    : Optional.empty();
        }
        if (event instanceof ModelCallEndEvent modelEnd) {
            // 调用序号与累计值由 DefaultAgentRuntime 补齐，这里先置 0。
            ChatUsage usage = modelEnd.getUsage();
            if (usage == null) {
                return Optional.empty();
            }
            return Optional.of(new AgentRuntimeEvent.Usage(
                    runId,
                    0,
                    usage.getInputTokens(),
                    usage.getOutputTokens(),
                    usage.getCachedTokens(),
                    usage.getCacheCreationTokens(),
                    usage.getReasoningTokens(),
                    usage.getToolUsePromptTokens(),
                    usage.getTotalTokens(),
                    0L,
                    0L,
                    0L));
        }
        if (event instanceof ToolResultEndEvent toolEnd) {
            // 耗时由 DefaultAgentRuntime 依据 ToolCallStartEvent 补齐，这里先置 0。
            return Optional.of(new AgentRuntimeEvent.ToolEnd(
                    runId,
                    toolEnd.getToolCallId(),
                    toolEnd.getToolCallName(),
                    toolEnd.getState() == null ? "UNKNOWN" : toolEnd.getState().name(),
                    0L));
        }
        if (event instanceof AgentEndEvent end) {
            // 最终正文由 DefaultAgentRuntime 累计后补齐，这里先置空。
            return Optional.of(new AgentRuntimeEvent.End(runId, end.getReplyId(), null));
        }
        if (event instanceof ExceedMaxItersEvent maxIters) {
            return Optional.of(new AgentRuntimeEvent.Error(
                    runId,
                    "MAX_ITERS_EXCEEDED",
                    "已达到最大迭代次数（" + maxIters.getCurrentIter() + "/" + maxIters.getMaxIters() + "）"));
        }
        if (event instanceof RequireExternalExecutionEvent external) {
            return Optional.of(new AgentRuntimeEvent.ExternalExecutionRequired(
                    runId, external.getReplyId(), PendingToolCalls.toContract(external.getToolCalls())));
        }
        if (event instanceof RequireUserConfirmEvent confirm) {
            // 权限决策为 ASK：Agent 暂停并等待人工确认，状态已持久化到 AgentStateStore。
            return Optional.of(new AgentRuntimeEvent.ConfirmRequired(
                    runId, PendingToolCalls.toContract(confirm.getToolCalls())));
        }

        log.debug("[runtime] 忽略未映射的 SDK 事件：runId={}，type={}", runId, event.getClass().getSimpleName());
        return Optional.empty();
    }

    /** 判断增量是否包含有效文本（避免空增量进入事件日志）。 */
    private static boolean hasText(String text) {
        return text != null && !text.isEmpty();
    }
}
