package org.example.scaffold.kafka;

/**
 * Kafka 主题默认名称常量。
 *
 * <p>实际名称可由 {@code demo.run.kafka.*-topic} 覆盖；常量仅作为默认值来源，避免字符串散落。
 */
public final class KafkaTopicNames {

    /** 任务命令主题（key=sessionId）。 */
    public static final String COMMANDS = "agent.runs.commands";

    /** 每 run 事件日志主题（key=runId）。 */
    public static final String EVENTS = "agent.runs.events";

    /** 非法命令死信主题。 */
    public static final String COMMANDS_DLT = "agent.runs.commands.dlt";

    private KafkaTopicNames() {
    }
}
