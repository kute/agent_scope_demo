package org.example.scaffold.common.logging;

import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.MDC;

/**
 * 日志上下文工具：统一管理 MDC 链路字段，供 log4j2.properties 中的日志格式输出。
 *
 * <p>字段约定：{@code traceId}、{@code spanId}、{@code runId}、{@code sessionId}、{@code userId}。
 * 通过 {@link #open(Map)} 打开作用域，作用域关闭时自动恢复进入前的 MDC 值，避免线程复用导致字段串扰。
 */
public final class LogContext {

    /** 链路追踪标识。 */
    public static final String TRACE_ID = "traceId";
    /** Span 标识。 */
    public static final String SPAN_ID = "spanId";
    /** 任务 run 标识。 */
    public static final String RUN_ID = "runId";
    /** 会话标识。 */
    public static final String SESSION_ID = "sessionId";
    /** 用户标识。 */
    public static final String USER_ID = "userId";

    private LogContext() {
    }

    /**
     * 打开日志上下文作用域：写入非空字段，空值会从 MDC 中移除。
     *
     * @param fields 需要写入的 MDC 字段，key 建议使用本类常量
     * @return 可关闭的作用域，关闭时恢复进入前的 MDC 状态
     */
    public static Scope open(Map<String, String> fields) {
        Map<String, String> previous = new LinkedHashMap<>();
        if (fields != null) {
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isBlank()) {
                    continue;
                }
                if (!previous.containsKey(key)) {
                    previous.put(key, MDC.get(key));
                }
                String value = entry.getValue();
                if (value == null || value.isBlank()) {
                    MDC.remove(key);
                } else {
                    MDC.put(key, value);
                }
            }
        }
        return new Scope(previous);
    }

    /**
     * 仅写入 traceId 的便捷作用域。
     *
     * @param traceId 链路追踪标识
     * @return 可关闭的作用域
     */
    public static Scope openTrace(String traceId) {
        return open(Map.of(TRACE_ID, traceId == null ? "" : traceId));
    }

    /**
     * 清理所有链路字段（仅用于测试或线程池复用前的兜底清理）。
     */
    public static void clear() {
        MDC.remove(TRACE_ID);
        MDC.remove(SPAN_ID);
        MDC.remove(RUN_ID);
        MDC.remove(SESSION_ID);
        MDC.remove(USER_ID);
    }

    /** MDC 作用域：关闭时把字段恢复为打开前的值。 */
    public static final class Scope implements AutoCloseable {

        private final Map<String, String> previous;
        private boolean closed;

        private Scope(Map<String, String> previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            for (Map.Entry<String, String> entry : previous.entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                if (value == null) {
                    MDC.remove(key);
                } else {
                    MDC.put(key, value);
                }
            }
        }
    }
}
