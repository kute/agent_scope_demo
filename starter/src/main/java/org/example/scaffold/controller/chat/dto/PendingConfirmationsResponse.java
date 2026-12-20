package org.example.scaffold.controller.chat.dto;

import java.util.List;
import org.example.scaffold.runtime.contract.AgentPendingToolCall;

/**
 * 会话待确认工具调用响应（页面刷新后还原确认卡片）。
 *
 * @param sessionId 会话标识
 * @param items     待确认工具调用；无待确认时为空列表
 */
public record PendingConfirmationsResponse(String sessionId, List<AgentPendingToolCall> items) {
}
