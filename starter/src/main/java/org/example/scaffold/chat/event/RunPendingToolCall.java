package org.example.scaffold.chat.event;

/**
 * SSE / 事件日志中的待确认工具调用摘要（稳定 JSON 结构，不暴露 SDK 类型）。
 *
 * @param toolCallId 工具调用标识
 * @param name       工具名称
 * @param inputJson  工具入参 JSON（无入参时为空串）
 */
public record RunPendingToolCall(String toolCallId, String name, String inputJson) {
}
