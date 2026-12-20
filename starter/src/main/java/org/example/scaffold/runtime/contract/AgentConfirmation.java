package org.example.scaffold.runtime.contract;

import java.util.Objects;

/**
 * 一次工具调用的人工确认决定（HITL）。
 *
 * <p>仅携带标识与决定，真正的 {@code ToolUseBlock} 由运行时按会话状态还原，
 * 避免前端伪造工具入参。
 *
 * @param toolCallId 待确认的工具调用标识
 * @param confirmed  是否允许执行
 * @param reason     拒绝原因（可选，仅拒绝时有意义）
 */
public record AgentConfirmation(String toolCallId, boolean confirmed, String reason) {

    /** 紧凑构造器：校验标识并裁剪拒绝原因。 */
    public AgentConfirmation {
        Objects.requireNonNull(toolCallId, "toolCallId 不能为空");
        if (toolCallId.isBlank()) {
            throw new IllegalArgumentException("toolCallId 不能为空");
        }
        if (reason != null && reason.isBlank()) {
            reason = null;
        }
    }
}
