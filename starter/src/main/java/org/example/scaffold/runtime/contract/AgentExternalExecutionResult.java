package org.example.scaffold.runtime.contract;

import java.util.Objects;

/**
 * 外部执行工具的结果回填（恢复暂停的 run 时由调用方提交）。
 *
 * @param toolCallId 等待外部执行的工具调用标识
 * @param name       工具名称（可选；为空时运行时按会话状态还原）
 * @param output     外部执行输出文本（成功为结果，失败为错误信息）
 * @param success    是否执行成功
 */
public record AgentExternalExecutionResult(
        String toolCallId, String name, String output, boolean success) {

    /** 紧凑构造器：校验标识并规范化输出与名称。 */
    public AgentExternalExecutionResult {
        Objects.requireNonNull(toolCallId, "toolCallId 不能为空");
        if (toolCallId.isBlank()) {
            throw new IllegalArgumentException("toolCallId 不能为空");
        }
        if (name != null && name.isBlank()) {
            name = null;
        }
        output = output == null ? "" : output;
    }
}
