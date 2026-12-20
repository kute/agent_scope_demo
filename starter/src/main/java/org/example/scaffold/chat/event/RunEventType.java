package org.example.scaffold.chat.event;

/**
 * SSE 事件类型：稳定契约，与 SDK 事件类解耦。
 *
 * <p>{@code wireName} 即 SSE {@code event:} 字段；终态事件（{@link #isTerminal()}）发送后服务端结束流。
 */
public enum RunEventType {

    /** Worker 领取并进入 RUNNING。 */
    RUN_STARTED("run_started", false),
    /** 思考增量。 */
    THINKING("thinking", false),
    /** 正文增量。 */
    CONTENT("content", false),
    /** 工具调用开始。 */
    TOOL_START("tool_start", false),
    /** 工具调用结束。 */
    TOOL_END("tool_end", false),
    /** 正常完成终态。 */
    RUN_COMPLETED("run_completed", true),
    /** 失败终态。 */
    RUN_FAILED("run_failed", true),
    /** 取消终态。 */
    RUN_CANCELLED("run_cancelled", true);

    private final String wireName;
    private final boolean terminal;

    RunEventType(String wireName, boolean terminal) {
        this.wireName = wireName;
        this.terminal = terminal;
    }

    /** SSE event 名称。 */
    public String wireName() {
        return wireName;
    }

    /** 是否为终态事件。 */
    public boolean isTerminal() {
        return terminal;
    }
}
