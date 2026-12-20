package org.example.scaffold.runtime;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.util.MessageUtils;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.runtime.contract.AgentPendingToolCall;

/**
 * 读取会话中「等待人工确认（ASKING）」的工具调用。
 *
 * <p>背景：AgentScope 2.0.5 在权限决策为 ASK 时会暂停执行，把最后一条 assistant 消息里的
 * {@code ToolUseBlock} 置为 {@link ToolCallState#ASKING} 并持久化到 {@code AgentStateStore}；
 * 此后同一 {@code (userId, sessionId)} 的任何一次调用都必须在消息 metadata 里携带
 * {@code agentscope_confirm_results}，否则直接抛 {@code IllegalStateException}。
 *
 * <p>本服务只做只读查询，供运行时在执行前判定「是否需要先确认」，也供接口层在页面刷新后
 * 还原待确认卡片。读取失败一律降级为「无待确认」，避免查询异常影响主链路。
 */
@Slf4j
public class PendingConfirmationService {

    /** AgentState 在存储中的 key（与 ReActAgent 内部约定一致）。 */
    private static final String AGENT_STATE_KEY = "agent_state";

    private final AgentStateStore stateStore;

    /**
     * 创建待确认查询服务。
     *
     * @param stateStore Agent 状态存储
     */
    public PendingConfirmationService(AgentStateStore stateStore) {
        this.stateStore = stateStore;
    }

    /**
     * 查询会话中处于 ASKING 状态的工具调用（原始 SDK 类型，仅运行时内部使用）。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     * @return 待确认工具调用；无待确认或读取失败时返回空列表
     */
    public List<ToolUseBlock> askingBlocks(String userId, String sessionId) {
        if (stateStore == null || sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        AgentState state;
        try {
            Optional<AgentState> loaded = stateStore.get(userId, sessionId, AGENT_STATE_KEY, AgentState.class);
            state = loaded == null ? null : loaded.orElse(null);
        } catch (RuntimeException e) {
            log.warn("[confirm] 读取会话状态失败，按无待确认处理：sessionId={}，error={}",
                    sessionId, e.getClass().getSimpleName());
            return List.of();
        }
        if (state == null) {
            return List.of();
        }
        List<Msg> context = state.getContext();
        if (context == null || context.isEmpty()) {
            return List.of();
        }
        Msg lastAssistant = null;
        for (int i = context.size() - 1; i >= 0; i--) {
            Msg message = context.get(i);
            if (message != null && message.getRole() == MsgRole.ASSISTANT) {
                lastAssistant = message;
                break;
            }
        }
        if (lastAssistant == null) {
            return List.of();
        }
        // 与 SDK 门禁保持一致：只有「还没有对应 tool_result」的调用才算待确认。
        // 拒绝（DENIED）时 SDK 只追加 DENIED 的 tool_result，不会修改 tool_use 的 ASKING 状态，
        // 若仅按 state 判定，拒绝后的调用会被误判为仍待确认，导致会话永久卡住。
        Set<String> pendingIds = MessageUtils.pendingToolUseIds(context);
        if (pendingIds.isEmpty()) {
            return List.of();
        }
        List<ToolUseBlock> asking = lastAssistant.getContent().stream()
                .filter(block -> block instanceof ToolUseBlock toolUse
                        && toolUse.getState() == ToolCallState.ASKING
                        && pendingIds.contains(toolUse.getId()))
                .map(ContentBlock.class::cast)
                .map(ToolUseBlock.class::cast)
                .toList();
        return asking;
    }

    /**
     * 查询会话中待确认工具调用的稳定摘要。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     * @return 待确认工具调用摘要；无待确认时返回空列表
     */
    public List<AgentPendingToolCall> find(String userId, String sessionId) {
        return PendingToolCalls.toContract(askingBlocks(userId, sessionId));
    }
}
