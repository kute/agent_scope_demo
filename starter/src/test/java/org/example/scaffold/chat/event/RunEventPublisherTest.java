package org.example.scaffold.chat.event;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;
import reactor.test.scheduler.VirtualTimeScheduler;

/**
 * 事件聚合发布器测试：时间窗口与字符阈值聚合、非增量事件前刷新、终态结束、
 * 不同事件类型切换刷新与写入失败有限重试后跳过。
 */
class RunEventPublisherTest {

    private static final String RUN_ID = "run-1";
    private static final long T0 = 1_700_000_000_000L;

    private InMemoryRunEventLog eventLog() {
        return new InMemoryRunEventLog(100, Duration.ofHours(2), new TestClock(T0));
    }

    private RunProperties properties(Duration window, int maxChars) {
        RunProperties properties = new RunProperties();
        properties.setEventCoalesceWindow(window);
        properties.setEventCoalesceMaxChars(maxChars);
        return properties;
    }

    @Test
    void deltasShouldCoalesceInWindowAndFlushBeforeNonDeltaEvents() {
        InMemoryRunEventLog eventLog = eventLog();
        RunEventPublisher publisher = new RunEventPublisher(
                eventLog, properties(Duration.ofMillis(80), 10),
                VirtualTimeScheduler.create());
        Sinks.Many<RunEvent> input = Sinks.many().unicast().onBackpressureBuffer();

        StepVerifier.create(publisher.publish(input.asFlux()))
                .then(() -> {
                    input.tryEmitNext(RunEvent.content(RUN_ID, "he"));
                    input.tryEmitNext(RunEvent.content(RUN_ID, "llo"));
                })
                .then(() -> {
                    // 尚未到聚合窗口：事件日志不应有事件
                    assertThat(eventLog.snapshot()).isEmpty();
                })
                .thenCancel()
                .verify();

        // 重新订阅新发布器验证完整时间线
        VirtualTimeScheduler scheduler = VirtualTimeScheduler.create();
        RunEventPublisher timedPublisher = new RunEventPublisher(
                eventLog, properties(Duration.ofMillis(80), 10), scheduler);
        Sinks.Many<RunEvent> stream = Sinks.many().unicast().onBackpressureBuffer();
        StepVerifier.create(timedPublisher.publish(stream.asFlux()))
                .then(() -> {
                    stream.tryEmitNext(RunEvent.content(RUN_ID, "he"));
                    stream.tryEmitNext(RunEvent.content(RUN_ID, "llo"));
                })
                .then(() -> scheduler.advanceTimeBy(Duration.ofMillis(80)))
                .assertNext(record -> {
                    assertThat(record.coordinate().format()).isEqualTo("0:0");
                    assertThat(record.event().type()).isEqualTo(RunEventType.CONTENT);
                    assertThat(record.event().delta()).isEqualTo("hello");
                })
                .then(() -> {
                    stream.tryEmitNext(RunEvent.thinking(RUN_ID, "th"));
                    stream.tryEmitNext(RunEvent.thinking(RUN_ID, "ink"));
                })
                .then(() -> scheduler.advanceTimeBy(Duration.ofMillis(80)))
                .assertNext(record -> {
                    assertThat(record.coordinate().format()).isEqualTo("0:1");
                    assertThat(record.event().type()).isEqualTo(RunEventType.THINKING);
                    assertThat(record.event().delta()).isEqualTo("think");
                })
                .then(() -> {
                    // 未到窗口的增量在工具事件前必须先刷新
                    stream.tryEmitNext(RunEvent.content(RUN_ID, "ab"));
                    stream.tryEmitNext(RunEvent.toolStart(RUN_ID, "call-1", "search"));
                })
                .assertNext(record -> {
                    assertThat(record.event().type()).isEqualTo(RunEventType.CONTENT);
                    assertThat(record.event().delta()).isEqualTo("ab");
                })
                .assertNext(record -> {
                    assertThat(record.event().type()).isEqualTo(RunEventType.TOOL_START);
                    assertThat(record.event().toolCallId()).isEqualTo("call-1");
                })
                .then(() -> stream.tryEmitNext(RunEvent.completed(
                        RUN_ID, "COMPLETED", "{\"tokens\":2}", "msg-out")))
                .assertNext(record -> {
                    assertThat(record.event().type()).isEqualTo(RunEventType.RUN_COMPLETED);
                    assertThat(record.event().outputMessageId()).isEqualTo("msg-out");
                })
                .verifyComplete();
    }

    @Test
    void maxCharsThresholdShouldFlushImmediatelyAndTypeChangeShouldResetPending() {
        InMemoryRunEventLog eventLog = eventLog();
        RunProperties properties = properties(Duration.ofSeconds(10), 3);
        RunEventPublisher publisher = new RunEventPublisher(
                eventLog, properties, VirtualTimeScheduler.create());
        Sinks.Many<RunEvent> input = Sinks.many().unicast().onBackpressureBuffer();

        StepVerifier.create(publisher.publish(input.asFlux()))
                .then(() -> {
                    input.tryEmitNext(RunEvent.content(RUN_ID, "ab"));
                    assertThat(eventLog.snapshot()).isEmpty();
                })
                .then(() -> input.tryEmitNext(RunEvent.content(RUN_ID, "c")))
                .assertNext(record -> {
                    assertThat(record.event().type()).isEqualTo(RunEventType.CONTENT);
                    assertThat(record.event().delta()).isEqualTo("abc");
                })
                .then(() -> {
                    input.tryEmitNext(RunEvent.content(RUN_ID, "x"));
                    input.tryEmitNext(RunEvent.thinking(RUN_ID, "y"));
                    input.tryEmitNext(RunEvent.content(RUN_ID, "z"));
                })
                .assertNext(record -> assertThat(record.event().delta()).isEqualTo("x"))
                .assertNext(record -> {
                    assertThat(record.event().type()).isEqualTo(RunEventType.THINKING);
                    assertThat(record.event().delta()).isEqualTo("y");
                })
                .thenCancel()
                .verify();

        // 完成上游时刷新最后一个未达阈值的增量
        InMemoryRunEventLog flushLog = eventLog();
        RunEventPublisher flushingPublisher = new RunEventPublisher(
                flushLog, properties(Duration.ofSeconds(10), 100), Schedulers.parallel());
        StepVerifier.create(flushingPublisher.publish(Flux.just(
                        RunEvent.content(RUN_ID, "last"))))
                .assertNext(record -> assertThat(record.event().delta()).isEqualTo("last"))
                .verifyComplete();
    }

    @Test
    void terminalEventShouldCompleteStreamAndIgnoreLaterEvents() {
        InMemoryRunEventLog eventLog = eventLog();
        RunEventPublisher publisher = new RunEventPublisher(
                eventLog, properties(Duration.ofMillis(1), 10), VirtualTimeScheduler.create());
        Sinks.Many<RunEvent> input = Sinks.many().unicast().onBackpressureBuffer();

        StepVerifier.create(publisher.publish(input.asFlux()))
                .then(() -> {
                    input.tryEmitNext(RunEvent.cancelled(RUN_ID, "用户取消"));
                    input.tryEmitNext(RunEvent.content(RUN_ID, "ignored"));
                })
                .assertNext(record -> {
                    assertThat(record.event().type()).isEqualTo(RunEventType.RUN_CANCELLED);
                    assertThat(record.event().reason()).isEqualTo("用户取消");
                })
                .verifyComplete();

        List<RunEventRecord> records = eventLog.snapshot();
        assertThat(records).hasSize(1);
        assertThat(records.get(0).event().type()).isEqualTo(RunEventType.RUN_CANCELLED);
    }

    @Test
    void appendFailureShouldRetryFiniteTimesThenSkipWithoutStoppingRun() {
        InMemoryRunEventLog delegate = eventLog();
        AtomicInteger attempts = new AtomicInteger();
        RunEventLog flakyLog = new RunEventLog() {
            @Override
            public EventCoordinate append(RunEvent event) {
                if (attempts.incrementAndGet() <= 3) {
                    throw new RunEventLogUnavailableException("暂时不可用");
                }
                return delegate.append(event);
            }

            @Override
            public int partitionFor(String runId) {
                return delegate.partitionFor(runId);
            }

            @Override
            public EventLogBounds bounds(int partition) {
                return delegate.bounds(partition);
            }

            @Override
            public Flux<RunEventRecord> readFrom(String runId, int partition, long startOffset) {
                return delegate.readFrom(runId, partition, startOffset);
            }

            @Override
            public int partitions() {
                return delegate.partitions();
            }
        };
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RunEventPublisher publisher = new RunEventPublisher(
                flakyLog,
                properties(Duration.ZERO, 10),
                VirtualTimeScheduler.create(),
                new RunMetrics(registry));

        StepVerifier.create(publisher.publish(Flux.just(
                        RunEvent.content(RUN_ID, "lost"),
                        RunEvent.toolStart(RUN_ID, "c-1", "tool"),
                        RunEvent.completed(RUN_ID, "COMPLETED", null, "msg-out"))))
                .assertNext(record -> assertThat(record.event().type())
                        .isEqualTo(RunEventType.TOOL_START))
                .assertNext(record -> assertThat(record.event().type())
                        .isEqualTo(RunEventType.RUN_COMPLETED))
                .verifyComplete();

        assertThat(attempts.get()).isEqualTo(5);
        assertThat(registry.find("agent.kafka.produce.failures").counter().count())
                .isEqualTo(3.0);
        assertThat(delegate.snapshot()).extracting(record -> record.event().type())
                .containsExactly(RunEventType.TOOL_START, RunEventType.RUN_COMPLETED);
    }
}
