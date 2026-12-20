package org.example.scaffold.chat.worker;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
import org.example.scaffold.persistence.message.ConversationMessage;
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
 * Worker 主流程测试（假运行时 + 内存事件日志 + SQLite）：事件顺序与增量聚合、输入解密与输出加密落库、
 * 终态事件、重复命令忽略、租约 fencing、run 超时与终态 CAS 并发取消收敛。
 */
class RunWorkerTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long T0 = 1_700_000_000_000L;
    private static final String USER = "u-1";
    private static final String TRACE = "trace-worker";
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
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("worker.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        jdbcTemplate = new JdbcTemplate(dataSource);
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        clock = new TestClock(T0);
        properties = new RunProperties();
        properties.setEventCoalesceWindow(Duration.ofSeconds(10));
        properties.setEventCoalesceMaxChars(512);
        properties.setLeaseDuration(Duration.ofMinutes(5));
        properties.setLeaseRenewInterval(Duration.ofMinutes(5));
        properties.setRunTimeout(Duration.ofMinutes(5));
        eventLog = new InMemoryRunEventLog(1000, Duration.ofHours(2), clock);
        registry = new SimpleMeterRegistry();
        metrics = new RunMetrics(registry);
        properties.setEventCoalesceWindow(Duration.ofSeconds(10));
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

    private RunCommand commandFor(AgentRunRecord run) {
        return RunCommand.start(run.runId(), run.sessionId(), TRACE);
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
    void shouldExecuteRunPersistEncryptedOutputAndPublishOrderedAggregatedEvents() {
        AgentRunRecord created = createRun("s-1", "请帮我计算 1+1");
        worker.handle(commandFor(created));

        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();
        assertThat(runStore.findById(created.runId()).orElseThrow().status())
                .isEqualTo(RunStatus.RUNNING);

        runtime.emit(created.runId(), new AgentRuntimeEvent.Thinking(created.runId(), "思"));
        runtime.emit(created.runId(), new AgentRuntimeEvent.Thinking(created.runId(), "考"));
        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "你"));
        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "好"));
        runtime.emit(created.runId(), new AgentRuntimeEvent.ToolStart(
                created.runId(), "call-1", "calculator"));
        runtime.emit(created.runId(), new AgentRuntimeEvent.ToolEnd(
                created.runId(), "call-1", "calculator", "SUCCESS", 12L));
        runtime.complete(created.runId());

        assertThat(worker.awaitIdle(Duration.ofSeconds(5))).isTrue();

        AgentRunRecord finished = runStore.findById(created.runId()).orElseThrow();
        assertThat(finished.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(finished.attempt()).isEqualTo(1);
        assertThat(finished.leaseOwner()).isNull();
        assertThat(finished.leaseUntil()).isNull();
        assertThat(finished.errorCode()).isNull();
        assertThat(finished.finishedAt()).isEqualTo(T0);
        assertThat(finished.outputMessageId()).isNotBlank();
        assertThat(runStore.findActiveBySession("s-1")).isEmpty();
        assertThat(runtime.cancelCalls()).isEmpty();

        // 运行时收到的是解密后的输入与归属/链路信息
        assertThat(runtime.command(created.runId()).input()).isEqualTo("请帮我计算 1+1");
        assertThat(runtime.command(created.runId()).userId()).isEqualTo(USER);
        assertThat(runtime.command(created.runId()).sessionId()).isEqualTo("s-1");
        assertThat(runtime.command(created.runId()).traceId()).isEqualTo(TRACE);

        // 输出消息解密可读且数据库仅保存密文
        ConversationMessage output = messageStore.findById(finished.outputMessageId()).orElseThrow();
        assertThat(output.role()).isEqualTo("ASSISTANT");
        assertThat(output.runId()).isEqualTo(created.runId());
        assertThat(output.userId()).isEqualTo(USER);
        assertThat(output.content()).isEqualTo("你好");
        String cipherText = jdbcTemplate.queryForObject(
                "SELECT content_encrypted FROM conversation_message WHERE message_id = ?",
                String.class,
                finished.outputMessageId());
        assertThat(cipherText).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(cipherText).doesNotContain("你好");

        // 事件顺序：started → 聚合 thinking → 聚合 content → tool_start → tool_end → completed
        assertThat(events()).extracting(RunEvent::type).containsExactly(
                RunEventType.RUN_STARTED,
                RunEventType.THINKING,
                RunEventType.CONTENT,
                RunEventType.TOOL_START,
                RunEventType.TOOL_END,
                RunEventType.RUN_COMPLETED);
        List<RunEventRecord> records = eventLog.snapshot();
        for (int i = 0; i < records.size(); i++) {
            assertThat(records.get(i).coordinate().format()).isEqualTo("0:" + i);
        }
        assertThat(records.get(1).event().delta()).isEqualTo("思考");
        assertThat(records.get(2).event().delta()).isEqualTo("你好");
        assertThat(records.get(3).event().toolCallId()).isEqualTo("call-1");
        assertThat(records.get(3).event().name()).isEqualTo("calculator");
        assertThat(records.get(4).event().state()).isEqualTo("SUCCESS");
        assertThat(records.get(4).event().durationMs()).isEqualTo(12L);
        RunEvent completedEvent = records.get(5).event();
        assertThat(completedEvent.status()).isEqualTo("COMPLETED");
        assertThat(completedEvent.outputMessageId()).isEqualTo(finished.outputMessageId());

        assertThat(registry.find("agent.run.created").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("agent.run.completed").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("agent.run.execution.duration").timer()).isNotNull();
    }

    @Test
    void runtimeErrorShouldSavePartialOutputAndMarkFailed() {
        AgentRunRecord created = createRun("s-2", "会失败的任务");
        worker.handle(commandFor(created));
        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();

        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "部分输出"));
        runtime.emit(created.runId(), new AgentRuntimeEvent.Error(
                created.runId(), "RUNTIME_ERROR", "模型调用失败"));
        runtime.complete(created.runId());

        assertThat(worker.awaitIdle(Duration.ofSeconds(5))).isTrue();

        AgentRunRecord failed = runStore.findById(created.runId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("RUNTIME_ERROR");
        assertThat(failed.errorMessage()).isEqualTo("模型调用失败");
        assertThat(failed.leaseOwner()).isNull();
        assertThat(failed.finishedAt()).isEqualTo(T0);
        assertThat(failed.outputMessageId()).isNotBlank();
        assertThat(runStore.findActiveBySession("s-2")).isEmpty();

        // 部分输出同样落库为助手消息
        ConversationMessage partial = messageStore.findById(failed.outputMessageId()).orElseThrow();
        assertThat(partial.content()).isEqualTo("部分输出");
        assertThat(partial.role()).isEqualTo("ASSISTANT");

        assertThat(events()).extracting(RunEvent::type).containsExactly(
                RunEventType.RUN_STARTED,
                RunEventType.CONTENT,
                RunEventType.RUN_FAILED);
        RunEvent failedEvent = events().get(2);
        assertThat(failedEvent.code()).isEqualTo("RUNTIME_ERROR");
        assertThat(failedEvent.message()).isEqualTo("模型调用失败");
        assertThat(count("agent.run.failed")).isEqualTo(1.0);
    }

    @Test
    void duplicateCommandsWhileRunningOrAfterTerminalShouldBeIgnored() {
        AgentRunRecord created = createRun("s-3", "重复命令");
        RunCommand command = commandFor(created);
        worker.handle(command);
        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();

        // RUNNING 状态收到重复命令：DB CAS 前已被状态拦截
        worker.handle(command);
        assertThat(runtime.subscribeCount(created.runId())).isEqualTo(1);

        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "完成"));
        runtime.complete(created.runId());
        assertThat(worker.awaitIdle(Duration.ofSeconds(5))).isTrue();
        int eventsBefore = eventLog.snapshot().size();

        // 终态后重复命令同样忽略，不追加事件、不重复执行
        worker.handle(command);
        assertThat(worker.awaitIdle(Duration.ofSeconds(1))).isTrue();
        assertThat(runtime.subscribeCount(created.runId())).isEqualTo(1);
        assertThat(eventLog.snapshot()).hasSize(eventsBefore);
        assertThat(runStore.findById(created.runId()).orElseThrow().status())
                .isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void losingLeaseShouldCancelLocalRuntimeWithoutWritingTerminalState() {
        AgentRunRecord created = createRun("s-4", "租约失效任务");
        worker.handle(commandFor(created));
        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();

        // 模拟租约被释放/接管：Worker 轮询数据库发现状态不再是自身 RUNNING 后中止本地执行
        assertThat(runStore.releaseLease(
                created.runId(), WORKER_ID, 1, clock.millis())).isTrue();
        assertThat(worker.awaitIdle(Duration.ofSeconds(5))).isTrue();

        AgentRunRecord latest = runStore.findById(created.runId()).orElseThrow();
        assertThat(latest.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(latest.leaseOwner()).isNull();
        assertThat(latest.outputMessageId()).isNull();
        assertThat(latest.finishedAt()).isNull();
        assertThat(runtime.cancelCalls()).containsExactly(created.runId());
        assertThat(events()).extracting(RunEvent::type)
                .containsExactly(RunEventType.RUN_STARTED);
        assertThat(count("agent.run.completed")).isZero();
        assertThat(count("agent.run.failed")).isZero();
        assertThat(count("agent.run.cancelled")).isZero();
    }

    @Test
    void runTimeoutShouldCancelRuntimeSavePartialOutputAndFailWithRunTimeout() {
        properties.setRunTimeout(Duration.ofMillis(150));
        worker.close();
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

        AgentRunRecord created = createRun("s-5", "超时任务");
        worker.handle(commandFor(created));
        assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();
        runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "超时前输出"));
        clock.advanceMillis(200L);
        assertThat(worker.awaitIdle(Duration.ofSeconds(5))).isTrue();

        AgentRunRecord failed = runStore.findById(created.runId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("RUN_TIMEOUT");
        assertThat(failed.errorMessage()).isNotBlank();
        assertThat(failed.leaseOwner()).isNull();
        assertThat(failed.outputMessageId()).isNotBlank();
        assertThat(runtime.cancelCalls()).containsExactly(created.runId());
        assertThat(messageStore.findById(failed.outputMessageId()).orElseThrow().content())
                .isEqualTo("超时前输出");
        assertThat(events()).extracting(RunEvent::type)
                .containsExactly(RunEventType.RUN_STARTED, RunEventType.RUN_FAILED);
        RunEvent failedEvent = events().get(1);
        assertThat(failedEvent.code()).isEqualTo("RUN_TIMEOUT");
    }

    @Test
    void shutdownAbortConcurrentWithFinalizeShouldNotLeaveOrphanOutputMessage() throws Exception {
        CountDownLatch savingOutput = new CountDownLatch(1);
        CountDownLatch releaseSave = new CountDownLatch(1);
        JdbcConversationMessageStore blockingMessageStore =
                new JdbcConversationMessageStore(
                        jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT)) {
                    @Override
                    public void save(ConversationMessage message) {
                        if ("ASSISTANT".equals(message.role())) {
                            savingOutput.countDown();
                            try {
                                if (!releaseSave.await(3, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("等待释放保存阻塞超时");
                                }
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("保存阻塞被中断", e);
                            }
                        }
                        super.save(message);
                    }
                };
        RunWorker racingWorker = new RunWorker(
                runStore,
                blockingMessageStore,
                runtime,
                eventLog,
                publisher,
                properties,
                metrics,
                new RunLeaseManager(runStore, properties, clock),
                clock,
                WORKER_ID);
        try {
            AgentRunRecord created = createRun("s-shutdown-race", "下线与终态并发任务");
            racingWorker.handle(commandFor(created));
            assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();

            runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "终态输出"));
            runtime.complete(created.runId());
            assertThat(savingOutput.await(3, TimeUnit.SECONDS)).isTrue();

            // 终态落库正在保存输出消息并持有 finalizeLock；此时下线中止必须等待其完成，
            // 否则可能先释放租约导致产出孤立助手消息且 run 回到 QUEUED。
            Thread abortThread = new Thread(racingWorker::abortInFlightForShutdown, "abort-shutdown");
            abortThread.start();
            Thread.sleep(150L);
            assertThat(abortThread.isAlive()).isTrue();
            releaseSave.countDown();
            abortThread.join(3000L);
            assertThat(abortThread.isAlive()).isFalse();
            assertThat(racingWorker.awaitIdle(Duration.ofSeconds(5))).isTrue();

            AgentRunRecord finished = runStore.findById(created.runId()).orElseThrow();
            assertThat(finished.status()).isEqualTo(RunStatus.COMPLETED);
            assertThat(finished.outputMessageId()).isNotBlank();
            assertThat(runStore.findActiveBySession("s-shutdown-race")).isEmpty();
            Integer assistantCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM conversation_message WHERE run_id = ? AND role = 'ASSISTANT'",
                    Integer.class,
                    created.runId());
            assertThat(assistantCount).isEqualTo(1);
            assertThat(events().stream()
                            .filter(event -> event.type() == RunEventType.RUN_COMPLETED)
                            .count())
                    .isEqualTo(1);
            assertThat(events().stream()
                            .filter(event -> event.type() == RunEventType.RUN_FAILED
                                    || event.type() == RunEventType.RUN_CANCELLED)
                            .count())
                    .isZero();
        } finally {
            releaseSave.countDown();
            racingWorker.close();
        }
    }

    @Test
    void completeCasFailureCausedByConcurrentCancelShouldConvergeToCancelledWithSingleOutput() {
        JdbcAgentRunStore concurrentCancelStore = new JdbcAgentRunStore(jdbcTemplate) {
            @Override
            public boolean complete(
                    String runId,
                    String leaseOwner,
                    int attempt,
                    String outputMessageId,
                    String usageJson,
                    long now) {
                // 模拟在 Worker 落 COMPLETED 前，取消接口并发写入 cancel_requested=1
                requestCancel(runId, now);
                return super.complete(
                        runId, leaseOwner, attempt, outputMessageId, usageJson, now);
            }
        };
        RunWorker concurrentWorker = new RunWorker(
                concurrentCancelStore,
                messageStore,
                runtime,
                eventLog,
                publisher,
                properties,
                metrics,
                new RunLeaseManager(concurrentCancelStore, properties, clock),
                clock,
                WORKER_ID);
        try {
            AgentRunRecord created = createRun("s-6", "并发取消任务");
            concurrentWorker.handle(commandFor(created));
            assertThat(runtime.awaitSubscribed(created.runId(), Duration.ofSeconds(3))).isTrue();

            runtime.emit(created.runId(), new AgentRuntimeEvent.Content(created.runId(), "并发取消输出"));
            runtime.complete(created.runId());
            assertThat(concurrentWorker.awaitIdle(Duration.ofSeconds(5))).isTrue();

            AgentRunRecord converged = runStore.findById(created.runId()).orElseThrow();
            assertThat(converged.status()).isEqualTo(RunStatus.CANCELLED);
            assertThat(converged.cancelRequested()).isTrue();
            assertThat(converged.outputMessageId()).isNotBlank();
            assertThat(converged.leaseOwner()).isNull();
            assertThat(runStore.findActiveBySession("s-6")).isEmpty();

            // 同一输出消息被复用，不保存重复助手消息
            Integer assistantCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM conversation_message WHERE run_id = ? AND role = 'ASSISTANT'",
                    Integer.class,
                    created.runId());
            assertThat(assistantCount).isEqualTo(1);
            assertThat(messageStore.findById(converged.outputMessageId()).orElseThrow().content())
                    .isEqualTo("并发取消输出");

            assertThat(events().stream()
                            .filter(event -> event.type() == RunEventType.RUN_COMPLETED)
                            .count())
                    .isZero();
            assertThat(events().stream()
                            .filter(event -> event.type() == RunEventType.RUN_CANCELLED)
                            .count())
                    .isEqualTo(1);
            assertThat(count("agent.run.cancelled")).isEqualTo(1.0);
            assertThat(count("agent.run.completed")).isZero();
        } finally {
            concurrentWorker.close();
        }
    }
}
