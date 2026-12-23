package org.example.scaffold.controller.chat.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 创建 run 请求体。
 *
 * @param sessionId      会话标识（必填，最长 191 字符）
 * @param input          用户输入文本（长度上限由 {@code demo.run.max-input-chars} 控制；
 *                       携带附件或确认决定时允许为空，此时服务端写入占位文案）
 * @param idempotencyKey 幂等键（可选；为空时由服务端生成，最长 128 字符）
 * @param attachmentIds  附件标识列表（可选；先通过 {@code POST /api/chat/attachments} 上传获取，
 *                       数量上限由 {@code demo.attachment.max-files-per-message} 控制）
 * @param confirmations  人工确认决定列表（可选；用于恢复被权限 ASK 暂停的会话，
 *                       工具调用由服务端按会话状态还原，前端只需给出标识与决定）
 * @param requestTools   请求级工具定义列表（可选；仅本次 run 生效）
 * @param externalExecutions 外部执行工具结果列表（可选；用于恢复外部执行工具暂停的会话）
 */
public record CreateRunRequest(
        @NotBlank(message = "sessionId 不能为空")
        @Size(max = 191, message = "sessionId 长度不能超过 191")
        String sessionId,
        String input,
        @Size(max = 128, message = "idempotencyKey 长度不能超过 128")
        String idempotencyKey,
        List<String> attachmentIds,
        List<@Valid ConfirmDecisionRequest> confirmations,
        List<@Valid RequestToolRequest> requestTools,
        List<@Valid ExternalExecutionResultRequest> externalExecutions) {

    /**
     * 兼容构造器：不含请求级工具与外部执行结果。
     *
     * @param sessionId      会话标识
     * @param input          用户输入
     * @param idempotencyKey 幂等键
     * @param attachmentIds  附件标识列表
     * @param confirmations  人工确认决定列表
     */
    public CreateRunRequest(
            String sessionId,
            String input,
            String idempotencyKey,
            List<String> attachmentIds,
            List<ConfirmDecisionRequest> confirmations) {
        this(sessionId, input, idempotencyKey, attachmentIds, confirmations, List.of(), List.of());
    }
}
