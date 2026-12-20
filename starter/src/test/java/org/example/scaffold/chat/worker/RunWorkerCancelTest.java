package org.example.scaffold.chat.worker;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.example.scaffold.chat.RecordingRunQueue;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventRecord;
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
 * Worker 取消测试：QUEUED 直接取消、RUNNING 取消标记由 Worker 检出并中断运行时、
 * 部分输出落库、取消幂等且终态事件只发一次。
 */
class RunWorkerCancelTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long T0 = 1_700_000_000_000L;
    private static final String USER = "u-1";
    private static final String TRACE = "trace-cancel";
    private static final String WORKER_ID = "worker-a";

    @TempDir
    Path tempDir;

    private JdbcTemplate jdbcTemplate;
    private JdbcAgentRunStore runStore;
    private JdbcConversationMessageStore messageStore;
    private TestClock clock;
    private RunProperties properties;
    private InMemoryRunEventLog eventLog;
    private SimpleMeterRegistry registry;
    private RunMetrics metrics;
    private RunEventPublisher publisher;
    private RecordingRunQueue queue;
    private ChatRunService runService;
    private FakeAgentRuntime runtime;
    private RunWorker worker;
    private int sequence;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("worker-cancel.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        jdbcTemplate = new JdbcTemplate(dataSource);
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        clock = new TestClock(T0);
        properties = new RunProperties();
        properties.setEventCoalesceWindow(Duration.ZERO);
        properties.setLeaseDuration(Duration.ofMinutes(5));
        properties.setLeaseRenewInterval(Duration.ofMinutes(5));
        properties.setRunTimeout(Duration.ofMinutes(5));
        eventLog = new InMemoryRunEventLog(1000, Duration.ofHours(2), clock);
        registry = new SimpleMeterRegistry();
        metrics = new RunMetrics(registry);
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
        return eventLog.snapshot().stream().map(RunEventRecord::event).toList();
    }

    private double count(String name) {
        io.micrometer.core.instrument.Counter counter = registry.find(name).counter();
        return counter == null ? 0.0 : counter.count();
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
    void cancellingQueuedRunShouldCancelImmediatelyAndPublishSingleTerminalEvent() {
        AgentRunRecord created = createRun("s-q", "排队取消任务");
        long now = clock.millis();

        ChatRunService.CancelOutcome first = runService.cancelRun(created.runId(), USER);
        assertThat(first.accepted()).isFalse();
        assertThat(first.run().status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(first.run().finishedAt()).isEqualTo(now);
        assertThat(first.run().leaseOwner()).isNull();
        assertThat(runStore.findActiveBySession("s-q")).isEmpty();

        ChatRunService.CancelOutcome second = runService.cancelRun(created.runId(), USER);
        assertThat(second.accepted()).isFalse();
        assertThat(second.run().status()).isEqualTo(RunStatus.CANCELLED);

        // 已取消 run 的迟到命令被 Worker 忽略
        worker.handle(RunCommand.start(created.runId(), created.sessionId(), TRACE));
        assertThat(worker.awaitIdle(Duration.ofSeconds(1))).isTrue();
        assertThat(runtime.subscribeCount(created.runId())).isZero();

        assertThat(events()).extracting(RunEvent::type)
                .containsExactly(RunEventType.RUN_CANCELLED);
        assertThat(events().get(0).reason()).isEqualTo("用户取消");
        assertThat(count("agent.run.cancelled")).isEqualTo(1.0);
    }

    @Test
    void cancellingRunningRunShouldInterruptRuntimeSavePartialOutputAndConvergeToCancelled() {
        AgentRunRecord created = createRun("s-r", "执行中取消任务");
        worker.handle(RunCommand.start(created.runId(), created.sessionId(), TRACE));
        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();

        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "部分输出"));
        awaitEvent(RunEventType.CONTENT);

        // RUNNING 取消：接口写标记并返回 202 语义；重复调用幂等
        ChatRunService.CancelOutcome accepted = runService.cancelRun(created.runId(), USER);
        assertThat(accepted.accepted()).isTrue();
        assertThat(accepted.run().status()).isEqualTo(RunStatus.RUNNING);
        assertThat(accepted.run().cancelRequested()).isTrue();
        ChatRunService.CancelOutcome repeated = runService.cancelRun(created.runId(), USER);
        assertThat(repeated.accepted()).isTrue();
        assertThat(repeated.run().cancelRequested()).isTrue();

        assertThat(worker.awaitIdle(Duration.ofSeconds(5))).isTrue();

        AgentRunRecord cancelled = runStore.findById(created.runId()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(cancelled.cancelRequested()).isTrue();
        assertThat(cancelled.leaseOwner()).isNull();
        assertThat(cancelled.leaseUntil()).isNull();
        assertThat(cancelled.finishedAt()).isEqualTo(T0);
        assertThat(cancelled.outputMessageId()).isNotBlank();
        assertThat(runStore.findActiveBySession("s-r")).isEmpty();

        // 运行时被中断一次，部分输出保存为助手消息且仅保存一条
        assertThat(runtime.cancelCalls()).containsExactly(created.runId());
        assertThat(messageStore.findById(cancelled.outputMessageId()).orElseThrow().content())
                .isEqualTo("部分输出");
        Integer assistantCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversation_message WHERE run_id = ? AND role = 'ASSISTANT'",
                Integer.class,
                created.runId());
        assertThat(assistantCount).isEqualTo(1);
        String cipherText = jdbcTemplate.queryForObject(
                "SELECT content_encrypted FROM conversation_message WHERE message_id = ?",
                String.class,
                cancelled.outputMessageId());
        assertThat(cipherText).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(cipherText).doesNotContain("部分输出");

        // 事件：started → content → 唯一 cancelled 终态
        assertThat(events()).extracting(RunEvent::type).containsExactly(
                RunEventType.RUN_STARTED,
                RunEventType.CONTENT,
                RunEventType.RUN_CANCELLED);
        assertThat(events().get(0).sessionId()).isEqualTo("s-r");
        assertThat(events().get(0).traceId()).isEqualTo(TRACE);
        RunEvent cancelledEvent = events().get(2);
        assertThat(cancelledEvent.reason()).isEqualTo("用户取消");
        assertThat(count("agent.run.cancelled")).isEqualTo(1.0);
        assertThat(count("agent.run.completed")).isZero();

        // 再次取消已终态 run：幂等返回 200 语义，不追加事件
        ChatRunService.CancelOutcome afterTerminal = runService.cancelRun(created.runId(), USER);
        assertThat(afterTerminal.accepted()).isFalse();
        assertThat(afterTerminal.run().status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(events()).hasSize(3);
    }
}
