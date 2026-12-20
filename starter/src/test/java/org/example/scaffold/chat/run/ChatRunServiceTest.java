package org.example.scaffold.chat.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.util.List;
import org.example.scaffold.chat.RecordingRunQueue;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventRecord;
import org.example.scaffold.chat.event.RunEventType;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.message.ConversationMessage;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteDataSource;

/**
 * Run 业务服务测试（SQLite 临时库）：创建落库加密、幂等、单会话活跃冲突、限流、
 * 入队失败收敛、取消状态机与归属校验、历史消息游标分页。
 */
class ChatRunServiceTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long T0 = 1_700_000_000_000L;
    private static final String USER = "u-1";
    private static final String SESSION = "s-1";
    private static final String TRACE = "trace-1";

    @TempDir
    Path tempDir;

    private JdbcTemplate jdbcTemplate;
    private JdbcAgentRunStore runStore;
    private JdbcConversationMessageStore messageStore;
    private RecordingRunQueue queue;
    private TestClock clock;
    private InMemoryRunEventLog eventLog;
    private RunProperties properties;
    private SimpleMeterRegistry registry;
    private ChatRunService service;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("run-service.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        jdbcTemplate = new JdbcTemplate(dataSource);
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        queue = new RecordingRunQueue();
        clock = new TestClock(T0);
        eventLog = new InMemoryRunEventLog(100, java.time.Duration.ofHours(2), clock);
        properties = new RunProperties();
        registry = new SimpleMeterRegistry();
        service = new ChatRunService(
                runStore,
                messageStore,
                queue,
                eventLog,
                properties,
                new RunMetrics(registry),
                new DataSourceTransactionManager(dataSource),
                clock);
    }

    @Test
    void createRunShouldPersistEncryptedInputAndEnqueueStartCommand() {
        ChatRunService.CreateOutcome outcome =
                service.createRun(USER, SESSION, "请帮我整理合同条款", "idem-1", " trace-http ");

        assertThat(outcome.created()).isTrue();
        AgentRunRecord run = outcome.run();
        assertThat(run.runId()).isNotBlank();
        assertThat(run.sessionId()).isEqualTo(SESSION);
        assertThat(run.userId()).isEqualTo(USER);
        assertThat(run.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(run.attempt()).isZero();
        assertThat(run.maxAttempts()).isEqualTo(3);
        assertThat(run.idempotencyKey()).isEqualTo("idem-1");
        assertThat(run.traceId()).isEqualTo("trace-http");
        assertThat(run.startedAt()).isNull();
        assertThat(run.finishedAt()).isNull();
        assertThat(run.cancelRequested()).isFalse();

        // 持久化记录与输入消息：数据库只保存 ENC1 密文
        AgentRunRecord stored = runStore.findById(run.runId()).orElseThrow();
        assertThat(stored.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(stored.inputMessageId()).isNotBlank();
        ConversationMessage input = messageStore.findById(stored.inputMessageId()).orElseThrow();
        assertThat(input.role()).isEqualTo("USER");
        assertThat(input.sessionId()).isEqualTo(SESSION);
        assertThat(input.content()).isEqualTo("请帮我整理合同条款");

        String cipherText = jdbcTemplate.queryForObject(
                "SELECT content_encrypted FROM conversation_message WHERE message_id = ?",
                String.class,
                stored.inputMessageId());
        assertThat(cipherText).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(cipherText).doesNotContain("请帮我整理合同条款");

        String activeKey = jdbcTemplate.queryForObject(
                "SELECT active_key FROM agent_run WHERE run_id = ?", String.class, run.runId());
        assertThat(activeKey).isEqualTo("ACTIVE");

        assertThat(queue.commands()).hasSize(1);
        RunCommand command = queue.commands().get(0);
        assertThat(command.type()).isEqualTo(RunCommand.CommandType.START);
        assertThat(command.runId()).isEqualTo(run.runId());
        assertThat(command.sessionId()).isEqualTo(SESSION);
        assertThat(command.traceId()).isEqualTo("trace-http");

        assertThat(registry.find("agent.run.created").counter().count()).isEqualTo(1.0);
    }

    @Test
    void idempotentReplayShouldReturnExistingRunAndConflictOnDifferentRequest() {
        ChatRunService.CreateOutcome first =
                service.createRun(USER, SESSION, "同一个请求", "idem-1", TRACE);
        ChatRunService.CreateOutcome replay =
                service.createRun(USER, SESSION, "同一个请求", "idem-1", TRACE);

        assertThat(replay.created()).isFalse();
        assertThat(replay.run().runId()).isEqualTo(first.run().runId());
        assertThat(queue.commands()).hasSize(1);

        assertThatThrownBy(() -> service.createRun(USER, SESSION, "不同输入", "idem-1", TRACE))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.IDEMPOTENCY_CONFLICT);
                    assertThat(api.getStatus().value()).isEqualTo(409);
                });
        assertThatThrownBy(() -> service.createRun(USER, "s-other", "同一个请求", "idem-1", TRACE))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCodes.IDEMPOTENCY_CONFLICT));
        assertThat(queue.commands()).hasSize(1);
    }

    @Test
    void singleActiveRunPerSessionShouldReturn409WithActiveRunId() {
        ChatRunService.CreateOutcome first =
                service.createRun(USER, SESSION, "第一个任务", "idem-1", TRACE);

        assertThatThrownBy(() -> service.createRun(USER, SESSION, "第二个任务", "idem-2", TRACE))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.RUN_ALREADY_ACTIVE);
                    assertThat(api.getStatus().value()).isEqualTo(409);
                    assertThat(api.getDetails().get("activeRunId"))
                            .isEqualTo(first.run().runId());
                });
        assertThat(queue.commands()).hasSize(1);
        Integer messageCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversation_message WHERE session_id = ?",
                Integer.class,
                SESSION);
        assertThat(messageCount).isEqualTo(1);
    }

    @Test
    void activeRunLimitPerUserShouldReturn429() {
        properties.setMaxActivePerUser(1);
        service.createRun(USER, SESSION, "任务一", "idem-1", TRACE);

        assertThatThrownBy(() -> service.createRun(USER, "s-2", "任务二", "idem-2", TRACE))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.ACTIVE_RUN_LIMIT_EXCEEDED);
                    assertThat(api.getStatus().value()).isEqualTo(429);
                });
        // 其他用户不受影响
        assertThat(service.createRun("u-2", "s-3", "任务三", "idem-3", TRACE).created())
                .isTrue();
    }

    @Test
    void createRateLimitShouldReturn429AndRecoverAfterWindow() {
        properties.setCreateRateLimitPerMinute(1);
        service.createRun(USER, SESSION, "任务一", "idem-1", TRACE);

        // 同分钟第二次创建先触发限流（即使会话/活跃校验也不应通过）
        assertThatThrownBy(() -> service.createRun(USER, "s-2", "任务二", "idem-2", TRACE))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.RATE_LIMITED);
                    assertThat(api.getStatus().value()).isEqualTo(429);
                });

        clock.advanceMillis(60_000L);
        assertThat(service.createRun(USER, "s-2", "任务二", "idem-2", TRACE).created())
                .isTrue();
    }

    @Test
    void enqueueFailureShouldMarkRunFailedAndReturn503() {
        queue.setFailEnqueue(true);

        assertThatThrownBy(() -> service.createRun(USER, SESSION, "会入队失败", "idem-1", TRACE))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.RUNTIME_UNAVAILABLE);
                    assertThat(api.getStatus().value()).isEqualTo(503);
                });

        List<String> runIds = jdbcTemplate.queryForList(
                "SELECT run_id FROM agent_run", String.class);
        assertThat(runIds).hasSize(1);
        AgentRunRecord failed = runStore.findById(runIds.get(0)).orElseThrow();
        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("ENQUEUE_FAILED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT active_key FROM agent_run WHERE run_id = ?", String.class, failed.runId()))
                .isNull();
        assertThat(failed.finishedAt()).isNotNull();
        assertThat(runStore.findActiveBySession(SESSION)).isEmpty();

        List<RunEventRecord> events = eventLog.snapshot();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).event().type()).isEqualTo(RunEventType.RUN_FAILED);
        assertThat(events.get(0).event().code()).isEqualTo("ENQUEUE_FAILED");
        assertThat(registry.find("agent.run.failed").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("agent.kafka.produce.failures").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void invalidInputShouldBeRejectedBeforePersisting() {
        properties.setMaxInputChars(5);

        assertThatThrownBy(() -> service.createRun(USER, SESSION, " ", "idem-1", TRACE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRun(USER, SESSION, "123456", "idem-1", TRACE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("5");
        assertThatThrownBy(() -> service.createRun(" ", SESSION, "ok", "idem-1", TRACE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRun(USER, "", "ok", "idem-1", TRACE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRun(
                        USER, SESSION, "ok", "k".repeat(129), TRACE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("128");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_run", Integer.class)).isZero();
        assertThat(queue.commands()).isEmpty();
    }

    @Test
    void cancelQueuedRunShouldBeImmediateAndIdempotent() {
        String runId = service.createRun(USER, SESSION, "排队任务", "idem-1", TRACE)
                .run().runId();

        assertThatThrownBy(() -> service.cancelRun(runId, "other-user"))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getCode())
                        .isEqualTo(ApiErrorCodes.RUN_NOT_FOUND));
        assertThatThrownBy(() -> service.cancelRun("missing", USER))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value())
                        .isEqualTo(404));

        ChatRunService.CancelOutcome first = service.cancelRun(runId, USER);
        assertThat(first.accepted()).isFalse();
        assertThat(first.run().status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(first.run().cancelRequested()).isFalse();
        assertThat(first.run().finishedAt()).isNotNull();
        assertThat(runStore.findActiveBySession(SESSION)).isEmpty();

        ChatRunService.CancelOutcome replay = service.cancelRun(runId, USER);
        assertThat(replay.accepted()).isFalse();
        assertThat(replay.run().status()).isEqualTo(RunStatus.CANCELLED);

        List<RunEvent> cancelledEvents = eventLog.snapshot().stream()
                .map(RunEventRecord::event)
                .filter(event -> event.type() == RunEventType.RUN_CANCELLED)
                .toList();
        assertThat(cancelledEvents).hasSize(1);
        assertThat(cancelledEvents.get(0).runId()).isEqualTo(runId);
    }

    @Test
    void cancelRunningRunShouldOnlySetFlagUntilWorkerConverges() {
        String runId = service.createRun(USER, SESSION, "执行任务", "idem-1", TRACE)
                .run().runId();
        long now = clock.millis();
        assertThat(runStore.markRunning(runId, "worker-1", now + 60_000, now)).isTrue();

        ChatRunService.CancelOutcome accepted = service.cancelRun(runId, USER);
        assertThat(accepted.accepted()).isTrue();
        assertThat(accepted.run().status()).isEqualTo(RunStatus.RUNNING);
        assertThat(accepted.run().cancelRequested()).isTrue();

        ChatRunService.CancelOutcome repeated = service.cancelRun(runId, USER);
        assertThat(repeated.accepted()).isTrue();
        assertThat(repeated.run().status()).isEqualTo(RunStatus.RUNNING);
        assertThat(repeated.run().cancelRequested()).isTrue();
        assertThat(eventLog.snapshot()).isEmpty();

        assertThat(runStore.cancelRunning(runId, "worker-1", 1, null, null, now + 10))
                .isTrue();
        ChatRunService.CancelOutcome afterTerminal = service.cancelRun(runId, USER);
        assertThat(afterTerminal.accepted()).isFalse();
        assertThat(afterTerminal.run().status()).isEqualTo(RunStatus.CANCELLED);

        // 已完成 run 再次取消保持 200/已终态语义
        String completedId = service.createRun(USER, "s-2", "完成任务", "idem-2", TRACE)
                .run().runId();
        assertThat(runStore.markRunning(completedId, "worker-1", now + 60_000, now)).isTrue();
        assertThat(runStore.complete(completedId, "worker-1", 1, "msg-out", null, now + 20))
                .isTrue();
        ChatRunService.CancelOutcome completed = service.cancelRun(completedId, USER);
        assertThat(completed.accepted()).isFalse();
        assertThat(completed.run().status()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void getRunShouldEnforceOwnership() {
        AgentRunRecord created = service.createRun(USER, SESSION, "查任务", "idem-1", TRACE)
                .run();

        assertThat(service.getRun(created.runId(), USER).runId()).isEqualTo(created.runId());
        assertThatThrownBy(() -> service.getRun(created.runId(), "other-user"))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.RUN_NOT_FOUND);
                    assertThat(api.getStatus().value()).isEqualTo(404);
                });
        assertThatThrownBy(() -> service.getRun("missing", USER))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void listMessagesShouldPaginateByCursorAndEnforceOwnership() {
        String runId = service.createRun(USER, SESSION, "历史问题", "idem-1", TRACE)
                .run().runId();
        messageStore.save(new ConversationMessage(
                "m-1", SESSION, runId, USER, "ASSISTANT", "回答一", "text", null, T0 + 1000));
        messageStore.save(new ConversationMessage(
                "m-2", SESSION, runId, USER, "ASSISTANT", "回答二", "text", null, T0 + 2000));
        messageStore.save(new ConversationMessage(
                "m-3", SESSION, runId, USER, "ASSISTANT", "回答三", "text", null, T0 + 3000));

        ChatRunService.MessagePage first = service.listMessages(USER, SESSION, null, 2);
        assertThat(first.items()).extracting(ConversationMessage::messageId)
                .containsExactly("m-3", "m-2");
        assertThat(first.items()).extracting(ConversationMessage::content)
                .containsExactly("回答三", "回答二");
        assertThat(first.nextBefore()).isEqualTo((T0 + 2000) + ":m-2");

        ChatRunService.MessagePage second =
                service.listMessages(USER, SESSION, first.nextBefore(), 2);
        assertThat(second.items()).extracting(ConversationMessage::messageId)
                .containsExactly("m-1", second.items().get(1).messageId());
        assertThat(second.items().get(0).content()).isEqualTo("回答一");
        assertThat(second.items().get(1).content()).isEqualTo("历史问题");
        assertThat(second.nextBefore()).isNull();

        ChatRunService.MessagePage all = service.listMessages(USER, SESSION, null, 10);
        assertThat(all.items()).extracting(ConversationMessage::messageId)
                .containsExactly("m-3", "m-2", "m-1", second.items().get(1).messageId());
        assertThat(all.nextBefore()).isNull();

        assertThatThrownBy(() -> service.listMessages("other-user", SESSION, null, 10))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> {
                    ApiException api = (ApiException) error;
                    assertThat(api.getCode()).isEqualTo(ApiErrorCodes.NOT_FOUND);
                    assertThat(api.getStatus().value()).isEqualTo(404);
                });
        assertThatThrownBy(() -> service.listMessages(USER, "missing-session", null, 10))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value())
                        .isEqualTo(404));
        assertThatThrownBy(() -> service.listMessages(USER, SESSION, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.listMessages(USER, SESSION, null, 101))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.listMessages(USER, SESSION, "bad-cursor", 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.listMessages("", SESSION, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
