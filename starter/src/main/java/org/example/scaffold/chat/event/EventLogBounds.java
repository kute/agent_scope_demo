package org.example.scaffold.chat.event;

/**
 * 事件日志分区的水位信息。
 *
 * @param earliestOffset 分区最早可用 offset（为空时等于日志末尾 offset）
 * @param latestOffset   分区最新事件 offset；空日志为 {@code -1}
 */
public record EventLogBounds(long earliestOffset, long latestOffset) {

    /** 规范化构造：校验水位关系。 */
    public EventLogBounds {
        if (earliestOffset < 0) {
            throw new IllegalArgumentException("earliestOffset 不能为负数");
        }
        if (latestOffset < -1) {
            throw new IllegalArgumentException("latestOffset 不能小于 -1");
        }
    }

    /** 日志是否为空。 */
    public boolean isEmpty() {
        return latestOffset < earliestOffset;
    }

    /** 下一个可追加位置（日志末尾的下一个 offset）。 */
    public long nextOffset() {
        return latestOffset + 1;
    }
}
