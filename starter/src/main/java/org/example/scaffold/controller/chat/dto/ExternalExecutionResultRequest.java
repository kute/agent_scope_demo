package org.example.scaffold.controller.chat.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 外部执行工具结果回填请求体。
 *
 * @param toolCallId 等待外部执行的工具调用标识（必填）
 * @param name       工具名称（可选）
 * @param output     外部执行输出或错误信息
 * @param success    是否执行成功（缺省按成功处理）
 */
public record ExternalExecutionResultRequest(
        @NotBlank(message = "toolCallId 不能为空")
        String toolCallId,
        String name,
        String output,
        Boolean success) {
}
