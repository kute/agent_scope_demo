package org.example.scaffold.chat.memory;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.chat.event.EventCoordinate;
import org.example.scaffold.chat.event.EventLogBounds;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.event.RunEventRecord;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

/**
 * 内存事件日志：仅用于单元测试与本地 {@code demo.run.event-log=memory} 演示。
 *
 * <p>限制：进程内有效，单分区（partition=0），有界事件数与保留窗口；不提供跨实例重放。
 * 生产必须使用 Kafka 事件日志（按 runId 分区、SSE 按 offset 续流）。
 */
@Slf4j
public class InMemoryRunEventLog implements RunEventLog {

    private final int maxEvents;
    private final Duration retention;
    private final Clock clock;
    private final Object lock = new Object();
    private final Deque<StoredEvent> events = new ArrayDeque<>();
    private final Map<String, CopyOnWriteArrayList<SinkConsumer>> subscribers =
            new ConcurrentHashMap<>();
    private long nextOffset = 0L;

    /**
     * 创建内存事件日志。
     *
     * @param maxEvents 最大保留事件数（必须大于 0）
     * @param retention 保留窗口（必须为正）
     */
    public InMemoryRunEventLog(int maxEvents, Duration retention) {
        this(maxEvents, retention, Clock.systemUTC());
    }

    /**
     * 创建内存事件日志（可注入时钟，便于测试过期窗口）。
     *
     * @param maxEvents 最大保留事件数
     * @param retention 保留窗口
     * @param clock     时钟
     */
    public InMemoryRunEventLog(int maxEvents, Duration retention, Clock clock) {
        if (maxEvents < 1) {
            throw new IllegalArgumentException("内存事件日志最大事件数必须大于 0");
        }
        if (retention == null || retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("内存事件日志保留窗口必须为正");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.maxEvents = maxEvents;
        this.retention = retention;
        this.clock = clock;
    }

    @Override
    public EventCoordinate append(RunEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("事件不能为空");
        }
        RunEventRecord record;
        synchronized (lock) {
            evictExpired();
            EventCoordinate coordinate = new EventCoordinate(0, nextOffset++);
            record = new RunEventRecord(coordinate, event);
            events.addLast(new StoredEvent(record, clock.millis()));
            while (events.size() > maxEvents) {
                events.removeFirst();
            }
            CopyOnWriteArrayList<SinkConsumer> listeners = subscribers.get(event.runId());
            if (listeners != null) {
                for (SinkConsumer listener : listeners) {
                    listener.accept(record);
                }
                listeners.removeIf(item -> !item.active);
                if (listeners.isEmpty()) {
                    subscribers.remove(event.runId(), listeners);
                }
            }
        }
        return record.coordinate();
    }

    @Override
    public int partitionFor(String runId) {
        return 0;
    }

    @Override
    public int partitions() {
        return 1;
    }

    @Override
    public EventLogBounds bounds(int partition) {
        if (partition != 0) {
            throw new IllegalArgumentException("内存事件日志仅支持 partition=0");
        }
        synchronized (lock) {
            evictExpired();
            if (events.isEmpty()) {
                // 与 Kafka 语义对齐：空窗口最早可用 offset 为末尾位置，latestOffset 为前一条（相对窗口为空）
                return new EventLogBounds(nextOffset, nextOffset - 1L);
            }
            return new EventLogBounds(events.peekFirst().record().coordinate().offset(), nextOffset - 1L);
        }
    }

    @Override
    public Flux<RunEventRecord> readFrom(String runId, int partition, long startOffset) {
        if (partition != 0) {
            return Flux.error(new IllegalArgumentException("内存事件日志仅支持 partition=0"));
        }
        if (startOffset < 0) {
            return Flux.error(new IllegalArgumentException("startOffset 不能为负数"));
        }
        return Flux.create(sink -> {
            synchronized (lock) {
                evictExpired();
                List<RunEventRecord> snapshot = new ArrayList<>();
                boolean terminalSeen = false;
                for (StoredEvent stored : events) {
                    RunEventRecord record = stored.record();
                    if (record.event().runId().equals(runId)
                            && record.coordinate().offset() >= startOffset) {
                        snapshot.add(record);
                        if (record.event().isTerminal()) {
                            terminalSeen = true;
                            break;
                        }
                    }
                }
                SinkConsumer consumer = null;
                if (!terminalSeen) {
                    consumer = new SinkConsumer(sink);
                    subscribers.computeIfAbsent(runId, key -> new CopyOnWriteArrayList<>())
                            .add(consumer);
                    SinkConsumer registered = consumer;
                    sink.onCancel(() -> removeSubscriber(runId, registered));
                }
                for (RunEventRecord record : snapshot) {
                    if (sink.isCancelled()) {
                        break;
                    }
                    sink.next(record);
                }
                if (terminalSeen) {
                    sink.complete();
                }
            }
        });
    }

    /** 读取已保留的全部事件（测试辅助）。 */
    public List<RunEventRecord> snapshot() {
        synchronized (lock) {
            evictExpired();
            return events.stream().map(StoredEvent::record).toList();
        }
    }

    private void removeSubscriber(String runId, SinkConsumer consumer) {
        synchronized (lock) {
            CopyOnWriteArrayList<SinkConsumer> list = subscribers.get(runId);
            if (list == null) {
                return;
            }
            list.remove(consumer);
            if (list.isEmpty()) {
                subscribers.remove(runId, list);
            }
        }
    }

    private void evictExpired() {
        long cutoff = clock.millis() - retention.toMillis();
        while (!events.isEmpty() && events.peekFirst().timestamp < cutoff) {
            events.removeFirst();
        }
    }

    /** 已存储事件与写入时间。 */
    private record StoredEvent(RunEventRecord record, long timestamp) {
    }

    /** 活跃订阅：收到终态事件后发送完成并标记失效。 */
    private static final class SinkConsumer {
        private final FluxSink<RunEventRecord> sink;
        private boolean active = true;

        private SinkConsumer(FluxSink<RunEventRecord> sink) {
            this.sink = sink;
        }

        private void accept(RunEventRecord record) {
            if (!active || sink.isCancelled()) {
                active = false;
                return;
            }
            sink.next(record);
            if (record.event().isTerminal()) {
                active = false;
                sink.complete();
            }
        }
    }
}
