package org.example.scaffold.controller.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 单个工具调用的人工确认决定（HITL）。
 *
 * @param toolCallId 待确认的工具调用标识（必填）
 * @param confirmed  是否允许执行（必填）
 * @param reason     拒绝原因（可选，最长 200 字符，仅拒绝时有意义）
 */
public record ConfirmDecisionRequest(
        @NotBlank(message = "toolCallId 不能为空")
        String toolCallId,
        @NotNull(message = "confirmed 不能为空")
        Boolean confirmed,
        @Size(max = 200, message = "reason 长度不能超过 200")
        String reason) {
}
