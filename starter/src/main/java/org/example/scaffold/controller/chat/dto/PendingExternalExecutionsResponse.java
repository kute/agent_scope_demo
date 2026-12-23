package org.example.scaffold.controller.chat.dto;

import java.util.List;
import org.example.scaffold.runtime.contract.AgentPendingToolCall;

/**
 * 会话等待外部执行的工具调用响应。
 *
 * @param sessionId        会话标识
 * @param replyId          SDK 请求回复标识，可为空
 * @param pendingToolCalls 待外部执行的工具调用列表
 */
public record PendingExternalExecutionsResponse(
        String sessionId, String replyId, List<AgentPendingToolCall> pendingToolCalls) {
}
