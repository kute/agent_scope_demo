package org.example.scaffold.persistence.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * run 状态存储测试（SQLite 临时库）：插入查询、唯一约束、CAS 状态流转、租约与 Reaper 查询。
 */
class JdbcAgentRunStoreTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final String SESSION = "s-1";
    private static final String USER = "u-1";

    @TempDir
    Path tempDir;

    private SQLiteDataSource dataSource;
    private JdbcAgentRunStore store;

    @BeforeEach
    void setUp() {
        dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("run-store.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        store = new JdbcAgentRunStore(new JdbcTemplate(dataSource));
    }

    private static AgentRunRecord newRun(String runId, String sessionId, String idempotencyKey) {
        return new AgentRunRecord(
                runId,
                sessionId,
                USER,
                RunStatus.QUEUED,
                "msg-in-" + runId,
                null,
                null,
                null,
                0,
                3,
                null,
                null,
                false,
                idempotencyKey,
                "trace-" + runId,
                null,
                T0,
                null,
                null,
                T0);
    }

    @Test
    void insertShouldPersistAllFieldsAndBeQueryableByIdIdempotencyAndSession() {
        store.insert(newRun("run-1", SESSION, "idem-1"));

        AgentRunRecord loaded = store.findById("run-1").orElseThrow();
        assertThat(loaded.runId()).isEqualTo("run-1");
        assertThat(loaded.sessionId()).isEqualTo(SESSION);
        assertThat(loaded.userId()).isEqualTo(USER);
        assertThat(loaded.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(loaded.inputMessageId()).isEqualTo("msg-in-run-1");
        assertThat(loaded.outputMessageId()).isNull();
        assertThat(loaded.errorCode()).isNull();
        assertThat(loaded.errorMessage()).isNull();
        assertThat(loaded.attempt()).isZero();
        assertThat(loaded.maxAttempts()).isEqualTo(3);
        assertThat(loaded.leaseOwner()).isNull();
        assertThat(loaded.leaseUntil()).isNull();
        assertThat(loaded.cancelRequested()).isFalse();
        assertThat(loaded.idempotencyKey()).isEqualTo("idem-1");
        assertThat(loaded.traceId()).isEqualTo("trace-run-1");
        assertThat(loaded.usageJson()).isNull();
        assertThat(loaded.createdAt()).isEqualTo(T0);
        assertThat(loaded.startedAt()).isNull();
        assertThat(loaded.finishedAt()).isNull();
        assertThat(loaded.updatedAt()).isEqualTo(T0);

        assertThat(store.findByIdempotencyKey(USER, "idem-1")).isPresent();
        assertThat(store.findByIdempotencyKey("other-user", "idem-1")).isEmpty();
        assertThat(store.findActiveBySession(SESSION))
                .map(AgentRunRecord::runId)
                .contains("run-1");
        assertThat(store.findActiveByUser(USER))
                .extracting(AgentRunRecord::runId)
                .containsExactly("run-1");

        // active_key 列在活跃态固定为 ACTIVE，终态为 NULL
        String activeKey = new JdbcTemplate(dataSource).queryForObject(
                "SELECT active_key FROM agent_run WHERE run_id = ?", String.class, "run-1");
        assertEquals("ACTIVE", activeKey);
    }

    @Test
    void uniqueConstraintsShouldRejectDuplicateIdempotencyAndSecondActiveRunInSameSession() {
        store.insert(newRun("run-1", SESSION, "idem-1"));

        // 同一用户同一幂等键冲突
        assertThatThrownBy(() -> store.insert(newRun("run-2", "s-2", "idem-1")))
                .isInstanceOf(DataAccessException.class);

        // 同一会话第二个活跃 run 冲突
        assertThatThrownBy(() -> store.insert(newRun("run-3", SESSION, "idem-3")))
                .isInstanceOf(DataAccessException.class);

        // 其他会话同一用户的其他幂等键可正常插入
        store.insert(newRun("run-4", "s-2", "idem-4"));
        assertThat(store.findActiveByUser(USER))
                .extracting(AgentRunRecord::runId)
                .containsExactly("run-1", "run-4");

        // 终态释放 active_key 后，同一会话可创建新的活跃 run
        assertTrue(store.cancelQueued("run-1", T0 + 1000));
        assertEquals(null, new JdbcTemplate(dataSource).queryForObject(
                "SELECT active_key FROM agent_run WHERE run_id = ?", String.class, "run-1"));
        store.insert(newRun("run-5", SESSION, "idem-5"));
        assertThat(store.findActiveBySession(SESSION))
                .map(AgentRunRecord::runId)
                .contains("run-5");
    }

    @Test
    void markRunningShouldIncrementAttemptAndFenceByStatus() {
        store.insert(newRun("run-1", SESSION, "idem-1"));

        assertTrue(store.markRunning("run-1", "worker-a", T0 + 30_000, T0 + 1000));
        AgentRunRecord running = store.findById("run-1").orElseThrow();
        assertEquals(RunStatus.RUNNING, running.status());
        assertEquals(1, running.attempt());
        assertEquals("worker-a", running.leaseOwner());
        assertEquals(T0 + 30_000, running.leaseUntil());
        assertEquals(T0 + 1000, running.startedAt());
        assertEquals(T0 + 1000, running.updatedAt());

        // 重复领取（重复命令）必须失败
        assertFalse(store.markRunning("run-1", "worker-b", T0 + 60_000, T0 + 2000));
        assertFalse(store.markRunning("missing", "worker-a", T0 + 30_000, T0 + 2000));

        // 续租必须匹配 leaseOwner 与 attempt
        assertFalse(store.renewLease("run-1", "worker-b", 1, T0 + 60_000, T0 + 2000));
        assertFalse(store.renewLease("run-1", "worker-a", 2, T0 + 60_000, T0 + 2000));
        assertTrue(store.renewLease("run-1", "worker-a", 1, T0 + 60_000, T0 + 2000));
        AgentRunRecord renewed = store.findById("run-1").orElseThrow();
        assertEquals(T0 + 60_000, renewed.leaseUntil());
        assertEquals(T0 + 2000, renewed.updatedAt());
        assertEquals(1, renewed.attempt());
    }

    @Test
    void completeAndFailShouldRequireLeaseMatchAndNoCancelRequest() {
        store.insert(newRun("run-1", SESSION, "idem-1"));
        assertTrue(store.markRunning("run-1", "worker-a", T0 + 30_000, T0 + 1000));

        // 取消请求后完成/失败都必须失败，由取消链路收敛
        assertTrue(store.requestCancel("run-1", T0 + 2000));
        assertTrue(store.requestCancel("run-1", T0 + 2001)); // 重复请求幂等
        assertFalse(store.complete("run-1", "worker-a", 1, "msg-out-1", "{}", T0 + 3000));
        assertFalse(store.fail("run-1", "worker-a", 1, "ERR", "失败", null, null, T0 + 3000));

        // 取消生效：清理租约并写终态
        assertFalse(store.cancelRunning("run-1", "worker-b", 1, null, null, T0 + 3000));
        assertTrue(store.cancelRunning("run-1", "worker-a", 1, "msg-out-1", "{\"tokens\":1}", T0 + 3000));
        AgentRunRecord cancelled = store.findById("run-1").orElseThrow();
        assertEquals(RunStatus.CANCELLED, cancelled.status());
        assertTrue(cancelled.cancelRequested());
        assertEquals("msg-out-1", cancelled.outputMessageId());
        assertEquals("{\"tokens\":1}", cancelled.usageJson());
        assertEquals(null, cancelled.leaseOwner());
        assertEquals(null, cancelled.leaseUntil());
        assertEquals(T0 + 3000, cancelled.finishedAt());
        assertTrue(store.findActiveBySession(SESSION).isEmpty());

        // 正常完成链路
        store.insert(newRun("run-2", "s-2", "idem-2"));
        assertTrue(store.markRunning("run-2", "worker-a", T0 + 30_000, T0 + 1000));
        assertFalse(store.complete("run-2", "worker-b", 1, "msg-out-2", null, T0 + 3000));
        assertFalse(store.complete("run-2", "worker-a", 2, "msg-out-2", null, T0 + 3000));
        assertTrue(store.complete("run-2", "worker-a", 1, "msg-out-2", "{\"tokens\":2}", T0 + 3000));
        AgentRunRecord completed = store.findById("run-2").orElseThrow();
        assertEquals(RunStatus.COMPLETED, completed.status());
        assertEquals("msg-out-2", completed.outputMessageId());
        assertEquals("{\"tokens\":2}", completed.usageJson());
        assertEquals(null, completed.leaseOwner());
        assertEquals(null, completed.leaseUntil());
        assertEquals(null, completed.errorCode());
        assertEquals(T0 + 3000, completed.finishedAt());
        assertTrue(store.findActiveBySession("s-2").isEmpty());

        // 失败链路：保存错误码、安全文案与部分输出
        store.insert(newRun("run-3", "s-3", "idem-3"));
        assertTrue(store.markRunning("run-3", "worker-a", T0 + 30_000, T0 + 1000));
        assertTrue(store.fail(
                "run-3", "worker-a", 1, "RUN_TIMEOUT", "执行超时", "msg-partial", null, T0 + 4000));
        AgentRunRecord failed = store.findById("run-3").orElseThrow();
        assertEquals(RunStatus.FAILED, failed.status());
        assertEquals("RUN_TIMEOUT", failed.errorCode());
        assertEquals("执行超时", failed.errorMessage());
        assertEquals("msg-partial", failed.outputMessageId());
        assertTrue(store.findActiveBySession("s-3").isEmpty());
    }

    @Test
    void failQueuedAndReaperQueriesShouldSupportExpiredAndStaleReconciliation() {
        // 排队阶段入队失败
        store.insert(newRun("run-q", "s-q", "idem-q"));
        assertTrue(store.failQueued("run-q", "ENQUEUE_FAILED", "命令入队失败", T0 + 500));
        AgentRunRecord failedQueued = store.findById("run-q").orElseThrow();
        assertEquals(RunStatus.FAILED, failedQueued.status());
        assertEquals("ENQUEUE_FAILED", failedQueued.errorCode());
        assertEquals("命令入队失败", failedQueued.errorMessage());
        assertEquals(T0 + 500, failedQueued.finishedAt());
        assertTrue(store.findActiveBySession("s-q").isEmpty());
        // CAS 已终态后再次操作失败
        assertFalse(store.failQueued("run-q", "X", "Y", T0 + 600));
        assertFalse(store.markRunning("run-q", "worker-a", T0 + 30_000, T0 + 1000));

        // 租约过期：未超过最大次数 -> 重新入队，保留 active_key 与 attempt
        store.insert(newRun("run-exp-1", "s-exp-1", "idem-exp-1"));
        assertTrue(store.markRunning("run-exp-1", "worker-a", T0 + 10_000, T0 + 1000));
        assertThat(store.findExpiredRunning(T0 + 10_000, 10)).isEmpty();
        List<AgentRunRecord> expired = store.findExpiredRunning(T0 + 20_000, 10);
        assertThat(expired).extracting(AgentRunRecord::runId).containsExactly("run-exp-1");
        assertFalse(store.requeueExpired("run-exp-1", "worker-b", 1, T0 + 20_000));
        assertFalse(store.requeueExpired("run-exp-1", "worker-a", 2, T0 + 20_000));
        assertTrue(store.requeueExpired("run-exp-1", "worker-a", 1, T0 + 20_000));
        AgentRunRecord requeued = store.findById("run-exp-1").orElseThrow();
        assertEquals(RunStatus.QUEUED, requeued.status());
        assertEquals(1, requeued.attempt());
        assertThat(requeued.leaseOwner()).isNull();
        assertThat(requeued.leaseUntil()).isNull();
        assertEquals(T0 + 20_000, requeued.updatedAt());
        assertThat(store.findActiveBySession("s-exp-1"))
                .map(AgentRunRecord::runId)
                .contains("run-exp-1");

        // 租约过期：达到最大次数 -> 终态 FAILED
        store.insert(new AgentRunRecord(
                "run-exp-2", "s-exp-2", USER, RunStatus.QUEUED, null, null, null, null,
                0, 1, null, null, false, "idem-exp-2", null, null, T0, null, null, T0));
        // maxAttempts=1，领取后 attempt=1 达到上限，无法再次 markRunning；这里直接改状态模拟最后一次执行中过期
        assertTrue(store.markRunning("run-exp-2", "worker-a", T0 + 10_000, T0 + 1000));
        assertThat(store.findExpiredRunning(T0 + 20_000, 10))
                .extracting(AgentRunRecord::runId)
                .contains("run-exp-2");
        assertFalse(store.failExpired(
                "run-exp-2", "worker-a", 1, "LEASE_EXPIRED_MAX_ATTEMPTS", "租约过期", T0 + 5000));
        assertTrue(store.failExpired(
                "run-exp-2", "worker-a", 1, "LEASE_EXPIRED_MAX_ATTEMPTS", "租约过期", T0 + 20_000));
        AgentRunRecord expiredFailed = store.findById("run-exp-2").orElseThrow();
        assertEquals(RunStatus.FAILED, expiredFailed.status());
        assertEquals("LEASE_EXPIRED_MAX_ATTEMPTS", expiredFailed.errorCode());
        assertThat(expiredFailed.leaseOwner()).isNull();
        assertThat(expiredFailed.leaseUntil()).isNull();
        assertTrue(store.findActiveBySession("s-exp-2").isEmpty());

        // 滞留 QUEUED：updated_at 早于阈值才返回，按创建时间升序
        AgentRunRecord stale = store.findById("run-exp-1").orElseThrow();
        assertThat(store.findStaleQueued(T0 + 20_000, 10))
                .extracting(AgentRunRecord::runId)
                .contains("run-exp-1");
        assertThat(store.findStaleQueued(stale.updatedAt() - 1, 10)).isEmpty();
    }
}
