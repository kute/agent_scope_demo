package org.example.scaffold.controller.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 结构化输出请求体。
 *
 * @param sessionId 会话标识
 * @param input     用户输入
 * @param schema    目标 JSON Schema（JSON 字符串）
 */
public record StructuredOutputRequest(
        @NotBlank(message = "sessionId 不能为空")
        @Size(max = 191, message = "sessionId 长度不能超过 191")
        String sessionId,
        String input,
        String schema) {
}
