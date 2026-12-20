package org.example.scaffold.runtime.contract;

import java.util.Objects;

/**
 * 等待人工确认的工具调用摘要（稳定契约，不暴露 SDK 类型）。
 *
 * @param toolCallId 工具调用标识
 * @param name       工具名称
 * @param inputJson  工具入参 JSON（无入参时为空串）
 */
public record AgentPendingToolCall(String toolCallId, String name, String inputJson) {

    /** 紧凑构造器：校验标识与名称。 */
    public AgentPendingToolCall {
        Objects.requireNonNull(toolCallId, "toolCallId 不能为空");
        Objects.requireNonNull(name, "name 不能为空");
        inputJson = inputJson == null ? "" : inputJson;
    }
}
