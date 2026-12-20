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
import org.example.scaffold.chat.event.RunEventType;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteDataSource;

/**
 * Reaper 对账测试（SQLite 临时库）：租约过期重入队、超过最大次数失败并写终态事件、
 * 滞留 QUEUED 重发与节流、队列不可用容错、最老排队年龄指标与生命周期启停。
 */
class RunReaperTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final String USER = "u-1";

    @TempDir
    Path tempDir;

    private JdbcAgentRunStore runStore;
    private RecordingRunQueue queue;
    private InMemoryRunEventLog eventLog;
    private TestClock clock;
    private RunProperties properties;
    private SimpleMeterRegistry registry;
    private RunMetrics metrics;
    private RunReaper reaper;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("reaper.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        runStore = new JdbcAgentRunStore(new JdbcTemplate(dataSource));
        queue = new RecordingRunQueue();
        clock = new TestClock(T0);
        eventLog = new InMemoryRunEventLog(100, Duration.ofHours(2), clock);
        properties = new RunProperties();
        properties.setReaperInterval(Duration.ofSeconds(15));
        properties.setQueuedStaleThreshold(Duration.ofSeconds(30));
        registry = new SimpleMeterRegistry();
        metrics = new RunMetrics(registry);
        reaper = new RunReaper(runStore, queue, eventLog, properties, metrics, clock);
    }

    private void insertRun(
            String runId,
            String sessionId,
            RunStatus status,
            int attempt,
            int maxAttempts,
            String leaseOwner,
            Long leaseUntil,
            long createdAt,
            long updatedAt) {
        runStore.insert(new AgentRunRecord(
                runId,
                sessionId,
                USER,
                status,
                "msg-in-" + runId,
                null,
                null,
                null,
                attempt,
                maxAttempts,
                leaseOwner,
                leaseUntil,
                false,
                "idem-" + runId,
                null,
                null,
                createdAt,
                null,
                null,
                updatedAt));
    }

    @Test
    void expiredRunningBelowMaxAttemptsShouldRequeueAndEnqueueStartCommand() {
        insertRun("run-expired", "s-1", RunStatus.RUNNING, 1, 3,
                "worker-a", T0 + 10_000L, T0, T0);
        insertRun("run-fresh", "s-2", RunStatus.RUNNING, 1, 3,
                "worker-b", T0 + 50_000L, T0, T0);
        clock.setMillis(T0 + 20_000L);

        reaper.reapOnce();

        AgentRunRecord requeued = runStore.findById("run-expired").orElseThrow();
        assertThat(requeued.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(requeued.attempt()).isEqualTo(1);
        assertThat(requeued.leaseOwner()).isNull();
        assertThat(requeued.leaseUntil()).isNull();
        assertThat(requeued.errorCode()).isNull();
        assertThat(requeued.updatedAt()).isEqualTo(T0 + 20_000L);
        // 仍属于活跃 run，保持单会话活跃约束
        assertThat(runStore.findActiveBySession("s-1"))
                .map(AgentRunRecord::runId)
                .contains("run-expired");

        assertThat(runStore.findById("run-fresh").orElseThrow().status())
                .isEqualTo(RunStatus.RUNNING);
        assertThat(queue.commands()).hasSize(1);
        RunCommand command = queue.commands().get(0);
        assertThat(command.type()).isEqualTo(RunCommand.CommandType.START);
        assertThat(command.runId()).isEqualTo("run-expired");
        assertThat(command.sessionId()).isEqualTo("s-1");
        assertThat(registry.find("agent.run.retry").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("agent.run.reaper.recovered").counter().count())
                .isEqualTo(1.0);
        assertThat(eventLog.snapshot()).isEmpty();
    }

    @Test
    void expiredRunningAtMaxAttemptsShouldFailAndPublishTerminalEvent() {
        insertRun("run-max", "s-1", RunStatus.RUNNING, 3, 3,
                "worker-a", T0 + 10_000L, T0, T0);
        clock.setMillis(T0 + 20_000L);

        reaper.reapOnce();

        AgentRunRecord failed = runStore.findById("run-max").orElseThrow();
        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("LEASE_EXPIRED_MAX_ATTEMPTS");
        assertThat(failed.errorMessage()).isNotBlank();
        assertThat(failed.leaseOwner()).isNull();
        assertThat(failed.leaseUntil()).isNull();
        assertThat(failed.finishedAt()).isEqualTo(T0 + 20_000L);
        assertThat(runStore.findActiveBySession("s-1")).isEmpty();
        assertThat(queue.commands()).isEmpty();

        List<RunEventRecord> events = eventLog.snapshot();
        assertThat(events).hasSize(1);
        RunEvent event = events.get(0).event();
        assertThat(event.type()).isEqualTo(RunEventType.RUN_FAILED);
        assertThat(event.runId()).isEqualTo("run-max");
        assertThat(event.code()).isEqualTo("LEASE_EXPIRED_MAX_ATTEMPTS");
        assertThat(registry.find("agent.run.failed").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("agent.run.reaper.recovered").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void staleQueuedShouldBeResentWithThrottleAndNextAfterThreshold() {
        properties.setQueuedStaleThreshold(Duration.ofSeconds(30));
        insertRun("run-queued", "s-1", RunStatus.QUEUED, 0, 3,
                null, null, T0, T0);

        // 未超过阈值：不重发
        clock.setMillis(T0 + 20_000L);
        reaper.reapOnce();
        assertThat(queue.commands()).isEmpty();

        // 达到阈值：重发并刷新 updated_at 节流
        clock.setMillis(T0 + 30_000L);
        reaper.reapOnce();
        assertThat(queue.commands()).hasSize(1);
        assertThat(queue.commands().get(0).runId()).isEqualTo("run-queued");
        assertThat(runStore.findById("run-queued").orElseThrow().updatedAt())
                .isEqualTo(T0 + 30_000L);
        assertThat(registry.find("agent.run.retry").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("agent.run.queued.oldest.age").gauge().value())
                .isEqualTo(30.0);

        // 同一时刻再次扫描不重复重发
        reaper.reapOnce();
        assertThat(queue.commands()).hasSize(1);

        // 超过下一个阈值后再次重发
        clock.advanceMillis(30_000L);
        reaper.reapOnce();
        assertThat(queue.commands()).hasSize(2);
        assertThat(registry.find("agent.run.retry").counter().count()).isEqualTo(2.0);
    }

    @Test
    void queueFailureDuringReconciliationShouldNotAbortScan() {
        properties.setQueuedStaleThreshold(Duration.ofSeconds(30));
        insertRun("run-a", "s-1", RunStatus.RUNNING, 1, 3,
                "worker-a", T0 + 10_000L, T0, T0);
        insertRun("run-b", "s-2", RunStatus.QUEUED, 0, 3,
                null, null, T0, T0);
        queue.setFailEnqueue(true);
        clock.setMillis(T0 + 40_000L);

        reaper.reapOnce();

        assertThat(runStore.findById("run-a").orElseThrow().status())
                .isEqualTo(RunStatus.QUEUED);
        assertThat(runStore.findById("run-b").orElseThrow().updatedAt())
                .isEqualTo(T0 + 40_000L);
        assertThat(queue.commands()).isEmpty();
        assertThat(registry.find("agent.kafka.produce.failures").counter().count())
                .isEqualTo(2.0);
    }

    @Test
    void noQueuedRunShouldResetOldestQueuedMetricAndLifecycleShouldBeIdempotent() {
        registry.find("agent.run.queued.oldest.age").gauge().value();
        reaper.reapOnce();
        assertThat(registry.find("agent.run.queued.oldest.age").gauge().value())
                .isEqualTo(0.0);

        reaper.start();
        reaper.start();
        reaper.stop();
        reaper.stop();
        reaper.close();
    }
}
