package org.example.scaffold.controller.chat.dto;

import org.example.scaffold.persistence.run.AgentRunRecord;

/**
 * 取消 run 响应体。
 *
 * @param runId          运行标识
 * @param sessionId      会话标识
 * @param status         取消请求受理后的当前状态
 * @param accepted       是否已受理且等待 Worker 收敛（{@code true} 对应 202）
 * @param cancelRequested 是否已写入取消标记
 */
public record CancelRunResponse(
        String runId,
        String sessionId,
        String status,
        boolean accepted,
        boolean cancelRequested) {

    /**
     * 由 run 记录与受理结果构建响应。
     *
     * @param run      run 记录
     * @param accepted 是否已受理等待 Worker 收敛
     * @return 取消响应
     */
    public static CancelRunResponse from(AgentRunRecord run, boolean accepted) {
        return new CancelRunResponse(
                run.runId(),
                run.sessionId(),
                run.status().name(),
                accepted,
                run.cancelRequested());
    }
}
