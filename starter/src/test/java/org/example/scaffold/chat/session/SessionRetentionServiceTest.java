package org.example.scaffold.chat.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.message.ConversationMessage;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.RetentionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteDataSource;

/**
 * 会话数据保留清理测试：关闭开关不执行、消息与终态 run 分批删除、活跃 run 永不删除。
 */
class SessionRetentionServiceTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long NOW = 1_700_000_000_000L;
    private static final long DAY = 86_400_000L;

    @TempDir
    Path tempDir;

    private JdbcConversationMessageStore messageStore;
    private JdbcAgentRunStore runStore;
    private TestClock clock;
    private RetentionProperties properties;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("retention.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        clock = new TestClock(NOW);
        properties = new RetentionProperties();
        properties.setEnabled(true);
        properties.setMessageDays(90);
        properties.setRunDays(30);
        properties.setBatchSize(2);
    }

    private void saveMessage(String messageId, long createdAt) {
        messageStore.save(new ConversationMessage(
                messageId,
                "s-retention",
                null,
                "u-1",
                "USER",
                "清理测试消息-" + messageId,
                "text",
                null,
                createdAt));
    }

    private AgentRunRecord baseRun(String runId, String sessionId, long createdAt) {
        return new AgentRunRecord(
                runId,
                sessionId,
                "u-" + runId,
                RunStatus.QUEUED,
                null,
                null,
                null,
                null,
                0,
                3,
                null,
                null,
                false,
                "idem-" + runId,
                null,
                null,
                createdAt,
                null,
                null,
                createdAt);
    }

    private void saveTerminalRun(String runId, String sessionId, long createdAt, long finishedAt) {
        runStore.insert(baseRun(runId, sessionId, createdAt));
        long startedAt = createdAt + 1L;
        assertThat(runStore.markRunning(runId, "worker-1", startedAt + 60_000L, startedAt))
                .isTrue();
        assertThat(runStore.complete(runId, "worker-1", 1, null, null, finishedAt)).isTrue();
    }

    @Test
    void disabledRetentionShouldNotDeleteAnything() {
        properties.setEnabled(false);
        saveMessage("m-expired", NOW - 100 * DAY);
        saveTerminalRun("run-expired", "s-expired", NOW - 100 * DAY, NOW - 40 * DAY);
        SessionRetentionService service =
                new SessionRetentionService(messageStore, runStore, properties, clock);

        SessionRetentionService.CleanupResult result = service.cleanup();

        assertThat(result.deletedMessages()).isZero();
        assertThat(result.deletedRuns()).isZero();
        assertThat(messageStore.findById("m-expired")).isPresent();
        assertThat(runStore.findById("run-expired")).isPresent();
    }

    @Test
    void cleanupShouldDeleteExpiredMessagesAndTerminalRunsInBatchesButKeepActiveRuns() {
        // 5 条过期消息 + 1 条未过期消息；batchSize=2 验证多批循环直到不足一批
        for (int i = 1; i <= 5; i++) {
            saveMessage("m-old-" + i, NOW - 100 * DAY + i);
        }
        saveMessage("m-fresh", NOW - 10 * DAY);

        // 3 个过期终态 run + 1 个未过期终态 run + 过期的 QUEUED / RUNNING 各一个
        saveTerminalRun("run-old-1", "s-old-1", NOW - 100 * DAY, NOW - 40 * DAY);
        saveTerminalRun("run-old-2", "s-old-2", NOW - 100 * DAY, NOW - 40 * DAY + 1);
        saveTerminalRun("run-old-3", "s-old-3", NOW - 100 * DAY, NOW - 40 * DAY + 2);
        saveTerminalRun("run-fresh", "s-fresh", NOW - 20 * DAY, NOW - 5 * DAY);

        runStore.insert(baseRun("run-queued-old", "s-queued-old", NOW - 100 * DAY));
        runStore.insert(baseRun("run-running-old", "s-running-old", NOW - 100 * DAY));
        assertThat(runStore.markRunning(
                        "run-running-old", "worker-1", NOW - 100 * DAY + 60_000L, NOW - 100 * DAY))
                .isTrue();

        SessionRetentionService service =
                new SessionRetentionService(messageStore, runStore, properties, clock);

        SessionRetentionService.CleanupResult result = service.cleanup();

        assertThat(result.deletedMessages()).isEqualTo(5);
        assertThat(result.deletedRuns()).isEqualTo(3);

        for (int i = 1; i <= 5; i++) {
            assertThat(messageStore.findById("m-old-" + i)).isEmpty();
        }
        assertThat(messageStore.findById("m-fresh")).isPresent();

        assertThat(runStore.findById("run-old-1")).isEmpty();
        assertThat(runStore.findById("run-old-2")).isEmpty();
        assertThat(runStore.findById("run-old-3")).isEmpty();
        assertThat(runStore.findById("run-fresh")).isPresent();
        assertThat(runStore.findById("run-queued-old").orElseThrow().status())
                .isEqualTo(RunStatus.QUEUED);
        assertThat(runStore.findById("run-running-old").orElseThrow().status())
                .isEqualTo(RunStatus.RUNNING);

        // 空库再次清理安全返回 0
        SessionRetentionService.CleanupResult second = service.cleanup();
        assertThat(second.deletedMessages()).isZero();
        assertThat(second.deletedRuns()).isZero();
    }
}
