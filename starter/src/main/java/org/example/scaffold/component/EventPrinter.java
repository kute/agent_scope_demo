package org.example.scaffold.component;

import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ToolUseBlock;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;

/**
 * 事件流打印器：把 {@code agent.streamEvents(...)} 发出的细粒度 {@link AgentEvent} 渲染到控制台。
 *
 * <p>AgentScope 2.0.5 的事件模型（Message 与 Event 的区别）：
 * <ul>
 *   <li><b>Msg（消息）</b>：会话内容载体，包含 Role 与若干 ContentBlock，会进入对话上下文并发送给模型；</li>
 *   <li><b>AgentEvent（事件）</b>：流式过程信号，例如文本增量、思考增量、工具开始/结束、
 *       需要用户确认、Agent 开始/结束等，只用于展示与编排，不等同于上下文消息。</li>
 * </ul>
 *
 * <p>本类同时记录最后一个 {@link RequireUserConfirmEvent}，供 App 在流结束后发起 HITL 确认。
 */
@Slf4j
public class EventPrinter {

    /** 保存最近一次“需要用户确认”的事件（若存在）。 */
    private final AtomicReference<RequireUserConfirmEvent> pendingConfirm = new AtomicReference<>();

    /** 流式输出缓冲：按行聚合增量后再写日志，避免 SLF4J 逐 token 换行破坏可读性。 */
    private final StringBuilder streamBuffer = new StringBuilder();

    /** 当前缓冲内容对应的前缀：正文为空串，思考内容为 “[思考] ”。 */
    private String streamPrefix = "";

    /**
     * 处理单个事件并打印可读日志。
     *
     * @param event      AgentScope 事件
     * @param verbose    是否打印工具/生命周期等非文本事件
     */
    public void onEvent(AgentEvent event, boolean verbose) {
        if (event instanceof TextBlockDeltaEvent delta) {
            // 文本增量：按行聚合后通过日志输出，保持正文完整可读。
            appendStreamDelta(delta.getDelta(), "");
            return;
        }
        if (event instanceof ThinkingBlockDeltaEvent thinking) {
            // 思考增量（推理模型才会产生）：带 “[思考]” 前缀区分，默认只在 verbose 下展示。
            if (verbose) {
                appendStreamDelta(thinking.getDelta(), "[思考] ");
            }
            return;
        }
        if (event instanceof ToolCallStartEvent toolStart) {
            ensureNewLine();
            log.info("[事件] 调用工具: {} (toolCallId={})",
                    toolStart.getToolCallName(), toolStart.getToolCallId());
            return;
        }
        if (event instanceof ToolResultEndEvent toolEnd) {
            ensureNewLine();
            log.info("[事件] 工具结束: {} state={}",
                    toolEnd.getToolCallName(), toolEnd.getState());
            return;
        }
        if (event instanceof RequireUserConfirmEvent confirm) {
            ensureNewLine();
            // 记录待确认事件：流结束后由 App 询问用户并按需恢复执行。
            pendingConfirm.set(confirm);
            log.info("[事件] 需要用户确认（HITL），replyId={}", confirm.getReplyId());
            for (ToolUseBlock call : confirm.getToolCalls()) {
                log.info("       待确认工具: {} 参数={}", call.getName(), call.getInput());
            }
            return;
        }
        if (verbose && event instanceof AgentStartEvent start) {
            ensureNewLine();
            log.info("[事件] Agent 开始: name={} session={} replyId={}",
                    start.getName(), start.getSessionId(), start.getReplyId());
            return;
        }
        if (verbose && event instanceof AgentEndEvent end) {
            ensureNewLine();
            log.info("[事件] Agent 结束: replyId={}", end.getReplyId());
            return;
        }
        if (verbose) {
            // 其他事件（MODEL_CALL_START/END、TOOL_CALL_END、REQUEST_STOP 等）统一打印类型。
            ensureNewLine();
            log.info("[事件] {}", event.getType());
        }
    }

    /** 取出并清空最近一次待确认事件。 */
    public RequireUserConfirmEvent consumePendingConfirm() {
        return pendingConfirm.getAndSet(null);
    }

    /** 把流式缓冲中尚未换行的残余内容刷出为一条日志，避免与后续日志粘连。 */
    public void ensureNewLine() {
        flushStreamBuffer();
    }

    /** 追加流式增量：遇到换行时按完整行写日志，前缀变化时先刷出已有缓冲。 */
    private void appendStreamDelta(String delta, String prefix) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        if (streamBuffer.length() > 0 && !streamPrefix.equals(prefix)) {
            flushStreamBuffer();
        }
        streamPrefix = prefix;
        streamBuffer.append(delta);

        int newlineIndex;
        while ((newlineIndex = streamBuffer.indexOf("\n")) >= 0) {
            String line = streamBuffer.substring(0, newlineIndex);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            log.info("{}{}", streamPrefix, line);
            streamBuffer.delete(0, newlineIndex + 1);
        }
    }

    /** 将缓冲中的残余文本（未以换行结尾的部分）输出为一条日志。 */
    private void flushStreamBuffer() {
        if (streamBuffer.length() == 0) {
            return;
        }
        String tail = streamBuffer.toString();
        if (tail.endsWith("\r")) {
            tail = tail.substring(0, tail.length() - 1);
        }
        log.info("{}{}", streamPrefix, tail);
        streamBuffer.setLength(0);
    }

    /** 返回待确认的工具调用列表（没有则返回空列表）。 */
    public List<ToolUseBlock> pendingToolCalls() {
        RequireUserConfirmEvent event = pendingConfirm.get();
        return event == null ? List.of() : event.getToolCalls();
    }
}
