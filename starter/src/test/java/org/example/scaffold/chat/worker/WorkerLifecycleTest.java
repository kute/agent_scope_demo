package org.example.scaffold.chat.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.example.scaffold.chat.RecordingRunQueue;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventPublisher;
import org.example.scaffold.chat.event.RunEventType;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.run.ChatRunService;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteDataSource;
import reactor.core.scheduler.Schedulers;

/**
 * Worker 生命周期测试：启动/停止幂等、宽限期等待在途 run 自然完成、宽限期超时释放租约回
 * {@code QUEUED} 且不写终态事件、队列暂停/停止与 Reaper 启停。
 */
class WorkerLifecycleTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long T0 = 1_700_000_000_000L;
    private static final String USER = "u-1";
    private static final String TRACE = "trace-lifecycle";
    private static final String WORKER_ID = "worker-lifecycle";

    @TempDir
    Path tempDir;

    private JdbcAgentRunStore runStore;
    private JdbcConversationMessageStore messageStore;
    private TestClock clock;
    private RunProperties properties;
    private InMemoryRunEventLog eventLog;
    private RunEventPublisher publisher;
    private RecordingRunQueue queue;
    private ChatRunService runService;
    private FakeAgentRuntime runtime;
    private RunWorker worker;
    private RunReaper reaper;
    private WorkerLifecycle lifecycle;
    private int sequence;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("lifecycle.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        clock = new TestClock(T0);
        properties = new RunProperties();
        properties.setEventCoalesceWindow(Duration.ZERO);
        properties.setLeaseDuration(Duration.ofMinutes(5));
        properties.setLeaseRenewInterval(Duration.ofMinutes(5));
        properties.setRunTimeout(Duration.ofMinutes(5));
        properties.setShutdownGrace(Duration.ofSeconds(2));
        eventLog = new InMemoryRunEventLog(1000, Duration.ofHours(2), clock);
        RunMetrics metrics = new RunMetrics(new SimpleMeterRegistry());
        publisher = new RunEventPublisher(eventLog, properties, Schedulers.parallel(), metrics);
        queue = new RecordingRunQueue();
        runService = new ChatRunService(
                runStore,
                messageStore,
                queue,
                eventLog,
                properties,
                metrics,
                new DataSourceTransactionManager(dataSource),
                clock);
        runtime = new FakeAgentRuntime();
        worker = new RunWorker(
                runStore,
                messageStore,
                runtime,
                eventLog,
                publisher,
                properties,
                metrics,
                new RunLeaseManager(runStore, properties, clock),
                clock,
                WORKER_ID);
        reaper = mock(RunReaper.class);
        lifecycle = new WorkerLifecycle(queue, worker, reaper, properties);
    }

    @AfterEach
    void tearDown() {
        if (worker != null) {
            worker.close();
        }
    }

    private AgentRunRecord createRun(String sessionId, String input) {
        sequence++;
        return runService.createRun(USER, sessionId, input, "idem-" + sequence, TRACE).run();
    }

    private List<RunEvent> events() {
        return eventLog.snapshot().stream().map(record -> record.event()).toList();
    }

    private void awaitEvent(RunEventType type) {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (System.nanoTime() < deadline) {
            if (events().stream().anyMatch(event -> event.type() == type)) {
                return;
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("等待事件被中断: " + type, e);
            }
        }
        throw new AssertionError("未在超时前等到事件: " + type + "，当前=" + events());
    }

    @Test
    void startAndStopShouldBeIdempotentAndManageQueueAndReaper() {
        assertThat(lifecycle.isRunning()).isFalse();
        assertThat(lifecycle.isAutoStartup()).isTrue();
        assertThat(lifecycle.getPhase()).isZero();

        lifecycle.start();
        lifecycle.start();

        assertThat(lifecycle.isRunning()).isTrue();
        assertThat(queue.isRunning()).isTrue();
        assertThat(queue.handler()).isSameAs(worker);
        verify(reaper, times(1)).start();

        lifecycle.stop();
        lifecycle.stop();

        assertThat(lifecycle.isRunning()).isFalse();
        assertThat(queue.isRunning()).isFalse();
        assertThat(queue.pauseCount()).isEqualTo(1);
        assertThat(queue.stopCount()).isEqualTo(1);
        verify(reaper, times(1)).stop();
    }

    @Test
    void stopShouldWaitForInFlightRunToCompleteWithinGracePeriod() throws Exception {
        lifecycle.start();
        AgentRunRecord created = createRun("s-wait", "等待完成任务");
        worker.handle(RunCommand.start(created.runId(), created.sessionId(), TRACE));
        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();
        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "即将完成"));
        awaitEvent(RunEventType.CONTENT);

        ExecutorService stopExecutor = Executors.newSingleThreadExecutor();
        try {
            Future<?> stopFuture = stopExecutor.submit(() -> lifecycle.stop());
            long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
            while (queue.pauseCount() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(10L);
            }
            // 宽限期内不强制中止，stop 线程应仍在等待在途 run 结束
            assertThat(queue.pauseCount()).isEqualTo(1);
            assertThat(stopFuture.isDone()).isFalse();
            assertThat(worker.activeCount()).isEqualTo(1);

            runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "完成"));
            runtime.complete(created.runId());
            stopFuture.get(5, TimeUnit.SECONDS);
        } finally {
            stopExecutor.shutdownNow();
        }

        AgentRunRecord finished = runStore.findById(created.runId()).orElseThrow();
        assertThat(finished.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(finished.leaseOwner()).isNull();
        assertThat(finished.outputMessageId()).isNotBlank();
        assertThat(messageStore.findById(finished.outputMessageId()).orElseThrow().content())
                .isEqualTo("即将完成完成");
        assertThat(events()).extracting(RunEvent::type)
                .containsExactly(
                        RunEventType.RUN_STARTED,
                        RunEventType.CONTENT,
                        RunEventType.CONTENT,
                        RunEventType.RUN_COMPLETED);
        assertThat(queue.pauseCount()).isEqualTo(1);
        assertThat(queue.stopCount()).isEqualTo(1);
        verify(reaper, times(1)).stop();
    }

    @Test
    void stopShouldReleaseLeaseBackToQueuedWithoutTerminalStateAfterGraceTimeout() {
        properties.setShutdownGrace(Duration.ofMillis(100));
        lifecycle.start();
        AgentRunRecord created = createRun("s-grace", "宽限期超时任务");
        worker.handle(RunCommand.start(created.runId(), created.sessionId(), TRACE));
        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();
        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "部分输出"));
        awaitEvent(RunEventType.CONTENT);

        lifecycle.stop();

        AgentRunRecord released = runStore.findById(created.runId()).orElseThrow();
        assertThat(released.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(released.attempt()).isEqualTo(1);
        assertThat(released.leaseOwner()).isNull();
        assertThat(released.leaseUntil()).isNull();
        assertThat(released.outputMessageId()).isNull();
        assertThat(released.finishedAt()).isNull();
        assertThat(runStore.findActiveBySession("s-grace")).isPresent();
        assertThat(runtime.cancelCalls()).containsExactly(created.runId());
        assertThat(worker.activeCount()).isZero();
        assertThat(worker.awaitIdle(Duration.ofSeconds(1))).isTrue();

        // 不写终态事件，仅保留 run_started 与已发布的内容增量
        assertThat(events()).extracting(RunEvent::type)
                .containsExactly(RunEventType.RUN_STARTED, RunEventType.CONTENT);
        assertThat(events()).extracting(RunEvent::type)
                .doesNotContain(
                        RunEventType.RUN_COMPLETED,
                        RunEventType.RUN_FAILED,
                        RunEventType.RUN_CANCELLED);
        assertThat(queue.pauseCount()).isEqualTo(1);
        assertThat(queue.stopCount()).isEqualTo(1);
        verify(reaper, times(1)).stop();
    }
}
