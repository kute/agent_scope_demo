package org.example.component;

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
public class EventPrinter {

    /** 保存最近一次“需要用户确认”的事件（若存在）。 */
    private final AtomicReference<RequireUserConfirmEvent> pendingConfirm = new AtomicReference<>();

    /** 标记当前是否正在输出同一段文本块，用于换行控制。 */
    private boolean inTextBlock;

    /**
     * 处理单个事件并打印可读日志。
     *
     * @param event      AgentScope 事件
     * @param verbose    是否打印工具/生命周期等非文本事件
     */
    public void onEvent(AgentEvent event, boolean verbose) {
        if (event instanceof TextBlockDeltaEvent delta) {
            // 文本增量：流式输出的主要内容。
            System.out.print(delta.getDelta());
            inTextBlock = true;
            return;
        }
        if (event instanceof ThinkingBlockDeltaEvent thinking) {
            // 思考增量（推理模型才会产生）：用灰色标记前缀区分，默认只在 verbose 下展示。
            if (verbose) {
                ensureNewLine();
                System.out.print("[思考] " + thinking.getDelta());
            }
            return;
        }
        if (event instanceof ToolCallStartEvent toolStart) {
            ensureNewLine();
            System.out.println("[事件] 调用工具: " + toolStart.getToolCallName()
                    + " (toolCallId=" + toolStart.getToolCallId() + ")");
            return;
        }
        if (event instanceof ToolResultEndEvent toolEnd) {
            ensureNewLine();
            System.out.println("[事件] 工具结束: " + toolEnd.getToolCallName()
                    + " state=" + toolEnd.getState());
            return;
        }
        if (event instanceof RequireUserConfirmEvent confirm) {
            ensureNewLine();
            // 记录待确认事件：流结束后由 App 询问用户并按需恢复执行。
            pendingConfirm.set(confirm);
            System.out.println("[事件] 需要用户确认（HITL），replyId=" + confirm.getReplyId());
            for (ToolUseBlock call : confirm.getToolCalls()) {
                System.out.println("       待确认工具: " + call.getName() + " 参数=" + call.getInput());
            }
            return;
        }
        if (verbose && event instanceof AgentStartEvent start) {
            ensureNewLine();
            System.out.println("[事件] Agent 开始: name=" + start.getName()
                    + " session=" + start.getSessionId() + " replyId=" + start.getReplyId());
            return;
        }
        if (verbose && event instanceof AgentEndEvent end) {
            ensureNewLine();
            System.out.println("[事件] Agent 结束: replyId=" + end.getReplyId());
            return;
        }
        if (verbose) {
            // 其他事件（MODEL_CALL_START/END、TOOL_CALL_END、REQUEST_STOP 等）统一打印类型。
            ensureNewLine();
            System.out.println("[事件] " + event.getType());
        }
    }

    /** 取出并清空最近一次待确认事件。 */
    public RequireUserConfirmEvent consumePendingConfirm() {
        return pendingConfirm.getAndSet(null);
    }

    /** 若当前处于文本块中间，补一个换行，避免后续日志与正文粘连。 */
    public void ensureNewLine() {
        if (inTextBlock) {
            System.out.println();
            inTextBlock = false;
        }
    }

    /** 返回待确认的工具调用列表（没有则返回空列表）。 */
    public List<ToolUseBlock> pendingToolCalls() {
        RequireUserConfirmEvent event = pendingConfirm.get();
        return event == null ? List.of() : event.getToolCalls();
    }
}
