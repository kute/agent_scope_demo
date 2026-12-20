package org.example.scaffold.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolUseBlock;
import java.util.ArrayList;
import java.util.List;
import org.example.scaffold.runtime.contract.AgentPendingToolCall;

/**
 * {@code ToolUseBlock} → 稳定契约的转换工具：把 SDK 类型收敛为 {@link AgentPendingToolCall}。
 *
 * <p>工具入参只以 JSON 字符串形式向上暴露，避免把 SDK 类型泄漏到 Worker、SSE 与接口层。
 */
final class PendingToolCalls {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PendingToolCalls() {
    }

    /** 转换单个待确认工具调用。 */
    static AgentPendingToolCall toContract(ToolUseBlock block) {
        return new AgentPendingToolCall(block.getId(), block.getName(), inputJson(block));
    }

    /** 转换待确认工具调用列表。 */
    static List<AgentPendingToolCall> toContract(List<ToolUseBlock> blocks) {
        List<AgentPendingToolCall> items = new ArrayList<>(blocks.size());
        for (ToolUseBlock block : blocks) {
            items.add(toContract(block));
        }
        return List.copyOf(items);
    }

    /** 序列化工具入参；序列化失败时退化为原始内容或空串，绝不让确认链路因入参格式中断。 */
    private static String inputJson(ToolUseBlock block) {
        Object input = block.getInput();
        if (input == null || (input instanceof java.util.Map<?, ?> map && map.isEmpty())) {
            return block.getContent() == null ? "" : block.getContent();
        }
        try {
            return MAPPER.writeValueAsString(input);
        } catch (JsonProcessingException e) {
            return String.valueOf(input);
        }
    }
}
