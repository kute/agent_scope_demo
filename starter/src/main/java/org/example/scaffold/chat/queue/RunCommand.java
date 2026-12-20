package org.example.scaffold.chat.queue;

import java.util.Objects;

/**
 * Kafka 队列中的任务命令 JSON 载荷：只包含定位 run 所需的标识，不携带用户正文。
 *
 * @param runId     运行标识
 * @param sessionId 会话标识（Kafka key，保证同会话命令有序）
 * @param traceId   链路追踪标识，可为空
 * @param type      命令类型
 */
public record RunCommand(String runId, String sessionId, String traceId, CommandType type) {

    /** 命令类型；当前仅 START，预留后续控制命令扩展。 */
    public enum CommandType {
        /** 开始执行 run（Worker 通过 DB CAS 保证幂等）。 */
        START
    }

    /** 规范化构造：校验必填字段，type 为空时默认为 START。 */
    public RunCommand {
        requireText(runId, "runId");
        requireText(sessionId, "sessionId");
        if (type == null) {
            throw new IllegalArgumentException("命令类型不能为空");
        }
    }

    /**
     * 创建 START 命令。
     *
     * @param runId     运行标识
     * @param sessionId 会话标识
     * @param traceId   追踪标识，可为空
     * @return 任务命令
     */
    public static RunCommand start(String runId, String sessionId, String traceId) {
        return new RunCommand(runId, sessionId, traceId, CommandType.START);
    }

    private static void requireText(String value, String name) {
        if (Objects.isNull(value) || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }
}
