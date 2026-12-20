package org.example.scaffold.chat.sse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.example.scaffold.chat.RecordingRunQueue;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.event.EventCoordinate;
import org.example.scaffold.chat.event.EventLogBounds;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.event.RunEventLogUnavailableException;
import org.example.scaffold.chat.event.RunEventRecord;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.chat.run.ChatRunService;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteDataSource;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * SSE 订阅服务测试：按 offset 重放 + tail、Last-Event-ID 优先级、心跳、游标 400/410、
 * 终态合成事件、空闲数据库兜底、流中异常转换与断开不影响 run。
 */
class RunSseServiceTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long T0 = 1_700_000_000_000L;
    private static final String USER = "u-1";
    private static final String SESSION = "s-1";
    private static final String INPUT = "请帮我总结这份文档";
    private static final String TRACE = "trace-1";

    @TempDir
    Path tempDir;

    private JdbcAgentRunStore runStore;
    private RecordingRunQueue queue;
    private TestClock clock;
    private InMemoryRunEventLog eventLog;
    private RunProperties properties;
    private ChatRunService runService;
    private RunSseService sseService;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("sse.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        JdbcConversationMessageStore messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        clock = new TestClock(T0);
        queue = new RecordingRunQueue();
        eventLog = new InMemoryRunEventLog(100, Duration.ofHours(2), clock);
        properties = new RunProperties();
        properties.setSseHeartbeat(Duration.ZERO);
        properties.setSseIdleDbCheck(Duration.ZERO);
        runService = new ChatRunService(
                runStore,
                messageStore,
                queue,
                eventLog,
                properties,
                null,
                new DataSourceTransactionManager(dataSource),
                clock);
        sseService = new RunSseService(runService, eventLog, properties);
    }

    private String createRun() {
        return runService.createRun(USER, SESSION, INPUT, null, TRACE).run().runId();
    }

    private static RunEvent eventOf(ServerSentEvent<RunEvent> sse) {
        RunEvent event = sse.data();
        assertThat(event).isNotNull();
        return event;
    }

    @Test
    void shouldReplayFromCursorAndTailUntilTerminal() {
        String runId = createRun();
        eventLog.append(RunEvent.started(runId, SESSION, TRACE)); // 0:0
        eventLog.append(RunEvent.content(runId, "a")); // 0:1
        eventLog.append(RunEvent.content(runId, "b")); // 0:2

        Flux<ServerSentEvent<RunEvent>> stream =
                sseService.stream(USER, runId, "0:1", null);

        StepVerifier.create(stream)
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:2");
                    assertThat(sse.event()).isEqualTo("content");
                    assertThat(eventOf(sse).delta()).isEqualTo("b");
                })
                .then(() -> {
                    eventLog.append(RunEvent.toolStart(runId, "call-1", "calculator")); // 0:3
                    eventLog.append(RunEvent.completed(
                            runId, RunStatus.COMPLETED.name(), "{\"tokens\":1}", "msg-out")); // 0:4
                })
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:3");
                    assertThat(sse.event()).isEqualTo("tool_start");
                    assertThat(eventOf(sse).toolCallId()).isEqualTo("call-1");
                    assertThat(eventOf(sse).name()).isEqualTo("calculator");
                })
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:4");
                    assertThat(sse.event()).isEqualTo("run_completed");
                    assertThat(eventOf(sse).outputMessageId()).isEqualTo("msg-out");
                })
                .verifyComplete();
    }

    @Test
    void lastEventIdHeaderShouldTakePriorityOverQueryParameter() {
        String runId = createRun();
        eventLog.append(RunEvent.started(runId, SESSION, TRACE)); // 0:0
        eventLog.append(RunEvent.content(runId, "world")); // 0:1
        eventLog.append(RunEvent.completed(
                runId, RunStatus.COMPLETED.name(), null, "msg-out")); // 0:2

        Flux<ServerSentEvent<RunEvent>> headerWins =
                sseService.stream(USER, runId, "0:0", "0:2");
        StepVerifier.create(headerWins)
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:1");
                    assertThat(sse.event()).isEqualTo("content");
                })
                .assertNext(sse -> assertThat(sse.event()).isEqualTo("run_completed"))
                .verifyComplete();

        Flux<ServerSentEvent<RunEvent>> queryOnly =
                sseService.stream(USER, runId, null, "0:1");
        StepVerifier.create(queryOnly)
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:2");
                    assertThat(sse.event()).isEqualTo("run_completed");
                })
                .verifyComplete();
    }

    @Test
    void noCursorActiveRunShouldReadFromEarliestAndTailTheRun() {
        String runId = createRun();
        eventLog.append(RunEvent.started(runId, SESSION, TRACE)); // 0:0

        Flux<ServerSentEvent<RunEvent>> stream =
                sseService.stream(USER, runId, null, null);

        StepVerifier.create(stream)
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:0");
                    assertThat(sse.event()).isEqualTo("run_started");
                })
                .then(() -> eventLog.append(RunEvent.content(runId, "hello"))) // 0:1
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:1");
                    assertThat(sse.event()).isEqualTo("content");
                })
                .then(() -> eventLog.append(
                        RunEvent.completed(runId, RunStatus.COMPLETED.name(), null, "msg-out")))
                .assertNext(sse -> assertThat(sse.event()).isEqualTo("run_completed"))
                .verifyComplete();
    }

    @Test
    void invalidPartitionAndExpiredCursorShouldBeRejectedBeforeStream() {
        String runId = createRun();

        assertThatThrownBy(() -> sseService.stream(USER, runId, "not-a-cursor", null))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.INVALID_EVENT_CURSOR);
                    assertThat(api.getStatus().value()).isEqualTo(400);
                });

        // Header 优先：即使 query 合法也必须按 header 校验
        assertThatThrownBy(() -> sseService.stream(USER, runId, "bad", "0:0"))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCodes.INVALID_EVENT_CURSOR));

        assertThatThrownBy(() -> sseService.stream(USER, runId, "1:0", null))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.INVALID_EVENT_CURSOR);
                    assertThat(api.getStatus().value()).isEqualTo(400);
                });

        // 游标晚于当前水位同样属于非法游标（400），不回退读取
        assertThatThrownBy(() -> sseService.stream(USER, runId, "0:5", null))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.INVALID_EVENT_CURSOR);
                    assertThat(api.getStatus().value()).isEqualTo(400);
                });

        // 其他 run 的事件挤掉最早 offset，0:0 早于分区最早可用 offset -> 410
        for (int i = 0; i < 101; i++) {
            eventLog.append(RunEvent.content("filler-run", "x"));
        }
        assertThatThrownBy(() -> sseService.stream(USER, runId, "0:0", null))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.EVENT_CURSOR_EXPIRED);
                    assertThat(api.getStatus().value()).isEqualTo(410);
                });

        // run 已终态但游标对应事件已过期，同样返回 410 而不是静默漏事件
        assertThat(runStore.failQueued(runId, "ENQUEUE_FAILED", "入队失败", clock.millis()))
                .isTrue();
        assertThatThrownBy(() -> sseService.stream(USER, runId, "0:0", null))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCodes.EVENT_CURSOR_EXPIRED));
    }

    @Test
    void terminalRunWithoutCursorShouldEmitSingleSyntheticTerminalEvent() {
        String runId = createRun();
        eventLog.append(RunEvent.started(runId, SESSION, TRACE)); // 0:0
        eventLog.append(RunEvent.content(runId, "partial")); // 0:1
        assertThat(runStore.failQueued(runId, "ENQUEUE_FAILED", "入队失败", clock.millis()))
                .isTrue();

        StepVerifier.create(sseService.stream(USER, runId, null, null))
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:2");
                    assertThat(sse.event()).isEqualTo("run_failed");
                    RunEvent event = eventOf(sse);
                    assertThat(event.code()).isEqualTo("ENQUEUE_FAILED");
                    assertThat(event.message()).isEqualTo("入队失败");
                })
                .verifyComplete();

        // 终态 COMPLETED 同样直接补发合成终态，不回放历史增量
        String completedRunId = runService.createRun(USER, "s-2", INPUT, null, TRACE)
                .run().runId();
        long now = clock.millis();
        assertThat(runStore.markRunning(completedRunId, "worker-1", now + 60_000, now)).isTrue();
        assertThat(runStore.complete(
                completedRunId, "worker-1", 1, "msg-out", "{\"tokens\":5}", now + 1)).isTrue();

        StepVerifier.create(sseService.stream(USER, completedRunId, null, null))
                .assertNext(sse -> {
                    assertThat(sse.event()).isEqualTo("run_completed");
                    RunEvent event = eventOf(sse);
                    assertThat(event.status()).isEqualTo("COMPLETED");
                    assertThat(event.usageJson()).isEqualTo("{\"tokens\":5}");
                    assertThat(event.outputMessageId()).isEqualTo("msg-out");
                })
                .verifyComplete();
    }

    @Test
    void heartbeatShouldBeCommentWithoutIdAndStreamShouldEndAtTerminal() {
        properties.setSseHeartbeat(Duration.ofMillis(100));
        properties.setSseIdleDbCheck(Duration.ZERO);
        RunSseService service = new RunSseService(runService, eventLog, properties);
        String runId = createRun();

        Flux<ServerSentEvent<RunEvent>> stream =
                service.stream(USER, runId, null, null);

        StepVerifier.withVirtualTime(() -> stream)
                .thenAwait(Duration.ofMillis(100))
                .assertNext(sse -> {
                    assertThat(sse.comment()).isEqualTo(" heartbeat");
                    assertThat(sse.id()).isNull();
                    assertThat(sse.event()).isNull();
                    assertThat(sse.data()).isNull();
                })
                .then(() -> eventLog.append(
                        RunEvent.completed(runId, RunStatus.COMPLETED.name(), null, "msg-out")))
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:0");
                    assertThat(sse.event()).isEqualTo("run_completed");
                })
                .verifyComplete();
    }

    @Test
    void idleDatabaseCheckShouldEmitSyntheticTerminalWhenDbTerminalWithoutTerminalEvent() {
        properties.setSseIdleDbCheck(Duration.ofMillis(100));
        RunSseService service = new RunSseService(runService, eventLog, properties);
        String runId = createRun();
        long now = clock.millis();
        assertThat(runStore.markRunning(runId, "worker-1", now + 60_000, now)).isTrue();
        eventLog.append(RunEvent.started(runId, SESSION, TRACE)); // 0:0

        Flux<ServerSentEvent<RunEvent>> stream =
                service.stream(USER, runId, null, null);

        StepVerifier.withVirtualTime(() -> stream)
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:0");
                    assertThat(sse.event()).isEqualTo("run_started");
                })
                // 数据库仍为 RUNNING：空闲检查不产生事件
                .expectNoEvent(Duration.ofMillis(150))
                .then(() -> assertThat(runStore.fail(
                        runId, "worker-1", 1, "RUNTIME_ERROR", "执行失败", null, null, now + 2))
                        .isTrue())
                .thenAwait(Duration.ofMillis(60))
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:1");
                    assertThat(sse.event()).isEqualTo("run_failed");
                    assertThat(eventOf(sse).code()).isEqualTo("RUNTIME_ERROR");
                })
                .verifyComplete();
    }

    @Test
    void clientDisconnectShouldOnlyCancelSubscriptionAndKeepRunState() {
        String runId = createRun();
        long now = clock.millis();
        assertThat(runStore.markRunning(runId, "worker-1", now + 60_000, now)).isTrue();
        eventLog.append(RunEvent.started(runId, SESSION, TRACE));

        StepVerifier.create(sseService.stream(USER, runId, null, null))
                .assertNext(sse -> assertThat(sse.event()).isEqualTo("run_started"))
                .thenCancel()
                .verify();

        AgentRunRecord after = runStore.findById(runId).orElseThrow();
        assertThat(after.status()).isEqualTo(RunStatus.RUNNING);
        assertThat(after.cancelRequested()).isFalse();
        assertThat(after.leaseOwner()).isEqualTo("worker-1");
    }

    @Test
    void expiredInMemoryBoundsShouldKeepNextOffsetMonotonicForSyntheticTerminal() {
        String runId = createRun();
        eventLog.append(RunEvent.content("other-run", "x")); // 0:0
        clock.advance(Duration.ofHours(3)); // 全部事件过期，内存日志窗口为空但 nextOffset=1
        assertThat(runStore.failQueued(runId, "ENQUEUE_FAILED", "入队失败", clock.millis()))
                .isTrue();

        assertThat(eventLog.bounds(0).nextOffset()).isEqualTo(1L);
        StepVerifier.create(sseService.stream(USER, runId, null, null))
                .assertNext(sse -> {
                    assertThat(sse.id()).isEqualTo("0:1");
                    assertThat(sse.event()).isEqualTo("run_failed");
                })
                .verifyComplete();
    }

    @Test
    void streamErrorAfterStartShouldConvertToRunFailedEvent() {
        RunEventLog failingLog = new RunEventLog() {
            @Override
            public EventCoordinate append(RunEvent event) {
                return eventLog.append(event);
            }

            @Override
            public int partitionFor(String runId) {
                return eventLog.partitionFor(runId);
            }

            @Override
            public EventLogBounds bounds(int partition) {
                return eventLog.bounds(partition);
            }

            @Override
            public Flux<RunEventRecord> readFrom(String runId, int partition, long startOffset) {
                return Flux.error(new IllegalStateException("broker down"));
            }

            @Override
            public int partitions() {
                return eventLog.partitions();
            }
        };
        RunSseService service = new RunSseService(runService, failingLog, properties);
        String runId = createRun();

        StepVerifier.create(service.stream(USER, runId, null, null))
                .assertNext(sse -> {
                    assertThat(sse.event()).isEqualTo("run_failed");
                    RunEvent event = eventOf(sse);
                    assertThat(event.code()).isEqualTo("RUNTIME_UNAVAILABLE");
                    assertThat(event.message()).doesNotContain("broker down");
                })
                .verifyComplete();
    }

    @Test
    void unavailableEventLogShouldMapTo503BeforeStreamStarts() {
        RunEventLog unavailableLog = new RunEventLog() {
            @Override
            public EventCoordinate append(RunEvent event) {
                return eventLog.append(event);
            }

            @Override
            public int partitionFor(String runId) {
                return eventLog.partitionFor(runId);
            }

            @Override
            public EventLogBounds bounds(int partition) {
                throw new RunEventLogUnavailableException("metadata unavailable");
            }

            @Override
            public Flux<RunEventRecord> readFrom(String runId, int partition, long startOffset) {
                return Flux.empty();
            }

            @Override
            public int partitions() {
                return eventLog.partitions();
            }
        };
        RunSseService service = new RunSseService(runService, unavailableLog, properties);
        String runId = createRun();

        assertThatThrownBy(() -> service.stream(USER, runId, null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.RUNTIME_UNAVAILABLE);
                    assertThat(api.getStatus().value()).isEqualTo(503);
                });
    }

    @Test
    void streamShouldRejectRunOwnedByAnotherUserAsNotFound() {
        String runId = createRun();

        assertThatThrownBy(() -> sseService.stream("other-user", runId, null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.RUN_NOT_FOUND);
                    assertThat(api.getStatus().value()).isEqualTo(404);
                });
        assertThat(runStore.findById(runId)).isPresent();
        assertThat(List.of(runId)).isNotEmpty();
    }
}
