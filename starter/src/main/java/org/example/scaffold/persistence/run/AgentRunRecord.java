package org.example.scaffold.persistence.run;

import org.example.scaffold.chat.run.RunStatus;

/**
 * {@code agent_run} 表的一行记录模型（字段与建表脚本一一对应）。
 *
 * <p>{@code activeKey} 由 {@link RunStatus#activeKey()} 推导，不作为独立字段保存，避免状态与活跃标记不一致。
 * 可空列使用包装类型（{@code Long} / {@code String}），布尔列 {@code cancelRequested} 对应
 * SQLite {@code 0/1} 与 MySQL {@code TINYINT}。
 *
 * @param runId            运行标识（主键）
 * @param sessionId        会话标识
 * @param userId           所属用户标识
 * @param status           当前状态
 * @param inputMessageId   输入用户消息标识
 * @param outputMessageId  输出助手消息标识
 * @param errorCode        失败错误码
 * @param errorMessage     失败安全文案（不含堆栈与密钥）
 * @param attempt          已尝试次数，同时作为 fencing token
 * @param maxAttempts      最大尝试次数
 * @param leaseOwner       当前租约持有者（Worker 实例标识）
 * @param leaseUntil       租约过期时间（epoch millis）
 * @param cancelRequested  是否已请求取消（RUNNING 状态下由 Worker 轮询）
 * @param idempotencyKey   幂等键（同一用户下唯一）
 * @param traceId          链路追踪标识
 * @param usageJson        模型用量 JSON 摘要
 * @param createdAt        创建时间（epoch millis）
 * @param startedAt        首次开始执行时间（epoch millis）
 * @param finishedAt       终态时间（epoch millis）
 * @param updatedAt        最后更新时间（epoch millis）
 */
public record AgentRunRecord(
        String runId,
        String sessionId,
        String userId,
        RunStatus status,
        String inputMessageId,
        String outputMessageId,
        String errorCode,
        String errorMessage,
        int attempt,
        int maxAttempts,
        String leaseOwner,
        Long leaseUntil,
        boolean cancelRequested,
        String idempotencyKey,
        String traceId,
        String usageJson,
        long createdAt,
        Long startedAt,
        Long finishedAt,
        long updatedAt) {

    /** 规范化构造：校验必填字段与非负次数。 */
    public AgentRunRecord {
        requireText(runId, "runId");
        requireText(sessionId, "sessionId");
        requireText(userId, "userId");
        if (status == null) {
            throw new IllegalArgumentException("run 状态不能为空");
        }
        requireText(idempotencyKey, "idempotencyKey");
        if (attempt < 0) {
            throw new IllegalArgumentException("attempt 不能为负数");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts 必须大于 0");
        }
        if (createdAt <= 0 || updatedAt <= 0) {
            throw new IllegalArgumentException("createdAt 与 updatedAt 必须为正数时间戳");
        }
    }

    /** 是否为活跃状态（QUEUED / RUNNING）。 */
    public boolean isActive() {
        return status.isActive();
    }

    /** 是否为终态（COMPLETED / FAILED / CANCELLED）。 */
    public boolean isTerminal() {
        return status.isTerminal();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }
}
