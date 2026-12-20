package org.example.scaffold.runtime.contract;

import java.util.Objects;

/**
 * Agent 执行命令：一次 run 的最小输入。
 *
 * @param runId     运行标识，同时作为事件日志分区键与幂等键
 * @param sessionId 会话标识，同一会话的命令在 Kafka 中保持有序
 * @param userId    用户标识，用于归属校验与权限隔离
 * @param input     用户输入文本
 * @param traceId   链路追踪标识，可为空
 */
public record AgentCommand(String runId, String sessionId, String userId, String input, String traceId) {

    /** 紧凑构造器：对必填字段做快速校验，避免空值流入运行时。 */
    public AgentCommand {
        Objects.requireNonNull(runId, "runId 不能为空");
        Objects.requireNonNull(sessionId, "sessionId 不能为空");
        Objects.requireNonNull(userId, "userId 不能为空");
        Objects.requireNonNull(input, "input 不能为空");
    }
}
