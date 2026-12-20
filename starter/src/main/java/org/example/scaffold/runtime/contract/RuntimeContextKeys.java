package org.example.scaffold.runtime.contract;

/**
 * {@code RuntimeContext} 共享 key 常量。
 *
 * <p>直接复用 AgentScope 的 {@code io.agentscope.core.agent.RuntimeContext}，只集中定义 key，
 * 避免各模块各自写字符串导致拼写不一致。
 */
public final class RuntimeContextKeys {

    /** 运行标识。 */
    public static final String RUN_ID = "runId";

    /** 会话标识（SDK 自身也有 sessionId，这里用于显式透传）。 */
    public static final String SESSION_ID = "sessionId";

    /** 用户标识。 */
    public static final String USER_ID = "userId";

    /** 链路追踪标识。 */
    public static final String TRACE_ID = "traceId";

    private RuntimeContextKeys() {
    }
}
