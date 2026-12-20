package org.example.scaffold.chat.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteDataSource;
import org.example.scaffold.chat.run.RunStatus;

/**
 * 租约管理器测试（SQLite 临时库）：租约时长计算、按 leaseOwner + attempt 续租与 fencing 失败。
 */
class RunLeaseManagerTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final String USER = "u-1";
    private static final String SESSION = "s-1";

    @TempDir
    Path tempDir;

    private JdbcAgentRunStore runStore;
    private RunProperties properties;
    private RunLeaseManager leaseManager;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("lease.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        runStore = new JdbcAgentRunStore(new JdbcTemplate(dataSource));
        properties = new RunProperties();
        properties.setLeaseDuration(Duration.ofSeconds(30));
        properties.setLeaseRenewInterval(Duration.ofSeconds(10));
        leaseManager = new RunLeaseManager(runStore, properties, new TestClock(T0));
        runStore.insert(new AgentRunRecord(
                "run-1",
                SESSION,
                USER,
                RunStatus.QUEUED,
                "msg-in",
                null,
                null,
                null,
                0,
                3,
                null,
                null,
                false,
                "idem-1",
                null,
                null,
                T0,
                null,
                null,
                T0));
    }

    @Test
    void newLeaseUntilShouldUseConfiguredDuration() {
        assertThat(leaseManager.newLeaseUntil(T0)).isEqualTo(T0 + 30_000L);
        assertThat(leaseManager.leaseDuration()).isEqualTo(Duration.ofSeconds(30));
        assertThat(leaseManager.renewInterval()).isEqualTo(Duration.ofSeconds(10));

        properties.setLeaseDuration(Duration.ZERO);
        assertThat(leaseManager.newLeaseUntil(T0)).isEqualTo(T0 + 1L);
    }

    @Test
    void renewShouldUpdateLeaseOnlyForMatchingOwnerAndAttempt() {
        assertThat(runStore.markRunning("run-1", "worker-a", T0 + 30_000L, T0)).isTrue();

        assertThat(leaseManager.renew("run-1", "worker-a", 1, T0 + 5_000L)).isTrue();
        AgentRunRecord renewed = runStore.findById("run-1").orElseThrow();
        assertThat(renewed.leaseOwner()).isEqualTo("worker-a");
        assertThat(renewed.attempt()).isEqualTo(1);
        assertThat(renewed.leaseUntil()).isEqualTo(T0 + 35_000L);
        assertThat(renewed.updatedAt()).isEqualTo(T0 + 5_000L);
        assertThat(renewed.status()).isEqualTo(RunStatus.RUNNING);

        // 错误 owner 或 attempt 均视为租约失效（fencing）
        assertThat(leaseManager.renew("run-1", "worker-b", 1, T0 + 6_000L)).isFalse();
        assertThat(leaseManager.renew("run-1", "worker-a", 2, T0 + 6_000L)).isFalse();
        assertThat(leaseManager.renew("missing", "worker-a", 1, T0 + 6_000L)).isFalse();
        assertThat(runStore.findById("run-1").orElseThrow().leaseUntil())
                .isEqualTo(T0 + 35_000L);

        // 终态或退回 QUEUED 后不能续租
        assertThat(runStore.releaseLease("run-1", "worker-a", 1, T0 + 7_000L)).isTrue();
        assertThat(leaseManager.renew("run-1", "worker-a", 1, T0 + 8_000L)).isFalse();
        assertThat(runStore.findById("run-1").orElseThrow().status())
                .isEqualTo(RunStatus.QUEUED);
    }

    @Test
    void renewShouldUseInjectedClockWhenCalledWithoutNow() {
        assertThat(runStore.markRunning("run-1", "worker-a", T0 + 30_000L, T0)).isTrue();

        assertThat(leaseManager.renew("run-1", "worker-a", 1)).isTrue();
        AgentRunRecord renewed = runStore.findById("run-1").orElseThrow();
        assertThat(renewed.leaseUntil()).isEqualTo(T0 + 30_000L);
        assertThat(renewed.updatedAt()).isEqualTo(T0);
    }

    @Test
    void renewDueAndExpiredShouldFollowConfiguredBoundaries() {
        assertThat(leaseManager.isRenewDue(T0, T0 + 9_999L)).isFalse();
        assertThat(leaseManager.isRenewDue(T0, T0 + 10_000L)).isTrue();

        assertThat(leaseManager.isExpired(null, T0)).isTrue();
        assertThat(leaseManager.isExpired(T0, T0)).isFalse();
        assertThat(leaseManager.isExpired(T0 - 1L, T0)).isTrue();
        assertThat(leaseManager.isExpired(T0 + 1L, T0)).isFalse();
    }
}
