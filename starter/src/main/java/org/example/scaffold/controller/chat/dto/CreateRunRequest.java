package org.example.scaffold.controller.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 创建 run 请求体。
 *
 * @param sessionId      会话标识（必填，最长 191 字符）
 * @param input          用户输入文本（必填，长度上限由 {@code demo.run.max-input-chars} 控制）
 * @param idempotencyKey 幂等键（可选；为空时由服务端生成，最长 128 字符）
 */
public record CreateRunRequest(
        @NotBlank(message = "sessionId 不能为空")
        @Size(max = 191, message = "sessionId 长度不能超过 191")
        String sessionId,
        @NotBlank(message = "input 不能为空")
        String input,
        @Size(max = 128, message = "idempotencyKey 长度不能超过 128")
        String idempotencyKey) {
}
