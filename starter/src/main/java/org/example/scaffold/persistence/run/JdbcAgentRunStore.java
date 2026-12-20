package org.example.scaffold.persistence.run;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.example.scaffold.chat.run.RunStatus;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

/**
 * {@code agent_run} 表的 JDBC 实现：跨 SQLite / MySQL 的 run 状态持久化。
 *
 * <p>约定：
 * <ul>
 *   <li>SQL 集中在 {@link AgentRunSql}，全部使用 {@code ?} 占位符；</li>
 *   <li>所有状态流转都是单条 CAS 语句，受影响行数为 1 才返回 {@code true}，
 *       保证并发 Worker / Reaper / 取消请求之间只有一个操作生效；</li>
 *   <li>构造时校验表存在，缺表快速失败并提示执行初始化脚本；</li>
 *   <li>唯一约束冲突（幂等键或单会话活跃 run）以 {@link DataAccessException} 向上抛出，
 *       由上层转换为业务错误码。</li>
 * </ul>
 */
public class JdbcAgentRunStore implements AgentRunStore {

    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    /** 清理批大小上限，避免单条 IN 语句参数过多。 */
    private static final int MAX_BATCH_SIZE = 1000;

    /** 行映射：可空 BIGINT 通过 {@code wasNull()} 还原为 null，状态按枚举解析。 */
    private static final RowMapper<AgentRunRecord> ROW_MAPPER = (rs, rowNum) ->
            new AgentRunRecord(
                    rs.getString("run_id"),
                    rs.getString("session_id"),
                    rs.getString("user_id"),
                    RunStatus.parse(rs.getString("status")),
                    rs.getString("input_message_id"),
                    rs.getString("output_message_id"),
                    rs.getString("error_code"),
                    rs.getString("error_message"),
                    rs.getInt("attempt"),
                    rs.getInt("max_attempts"),
                    rs.getString("lease_owner"),
                    nullableLong(rs, "lease_until"),
                    rs.getInt("cancel_requested") != 0,
                    rs.getString("idempotency_key"),
                    rs.getString("trace_id"),
                    rs.getString("usage_json"),
                    rs.getLong("created_at"),
                    nullableLong(rs, "started_at"),
                    nullableLong(rs, "finished_at"),
                    rs.getLong("updated_at"));

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 run 存储并校验表结构。
     *
     * @param jdbcTemplate Spring JDBC 模板
     */
    public JdbcAgentRunStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        verifyTable();
    }

    /** 启动校验 run 表存在，避免运行期才发现缺表。 */
    private void verifyTable() {
        try {
            jdbcTemplate.query(AgentRunSql.PROBE, rs -> null);
        } catch (DataAccessException e) {
            throw new IllegalStateException(
                    "run 状态表未初始化: " + AgentRunSql.TABLE_NAME + "。" + SCHEMA_HINT, e);
        }
    }

    @Override
    public void insert(AgentRunRecord run) {
        if (run == null) {
            throw new IllegalArgumentException("run 记录不能为空");
        }
        try {
            jdbcTemplate.update(AgentRunSql.INSERT, ps -> bindInsert(ps, run));
        } catch (DataAccessException e) {
            throw e;
        }
    }

    @Override
    public Optional<AgentRunRecord> findById(String runId) {
        return queryOne(AgentRunSql.SELECT_BY_ID, ps -> ps.setString(1, runId));
    }

    @Override
    public Optional<AgentRunRecord> findByIdempotencyKey(String userId, String idempotencyKey) {
        return queryOne(AgentRunSql.SELECT_BY_IDEMPOTENCY, ps -> {
            ps.setString(1, userId);
            ps.setString(2, idempotencyKey);
        });
    }

    @Override
    public Optional<AgentRunRecord> findActiveBySession(String sessionId) {
        return queryOne(AgentRunSql.SELECT_ACTIVE_BY_SESSION, ps -> {
            ps.setString(1, sessionId);
            ps.setString(2, AgentRunSql.ACTIVE_KEY);
        });
    }

    @Override
    public List<AgentRunRecord> findActiveByUser(String userId) {
        try {
            return jdbcTemplate.query(AgentRunSql.SELECT_ACTIVE_BY_USER, ROW_MAPPER, userId, AgentRunSql.ACTIVE_KEY);
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询用户活跃 run 列表失败", e);
        }
    }

    @Override
    public boolean markRunning(String runId, String leaseOwner, long leaseUntil, long now) {
        return update(AgentRunSql.MARK_RUNNING, ps -> {
            ps.setString(1, leaseOwner);
            ps.setLong(2, leaseUntil);
            ps.setLong(3, now);
            ps.setLong(4, now);
            ps.setString(5, runId);
        }) == 1;
    }

    @Override
    public boolean renewLease(
            String runId, String leaseOwner, int attempt, long leaseUntil, long now) {
        return update(AgentRunSql.RENEW_LEASE, ps -> {
            ps.setLong(1, leaseUntil);
            ps.setLong(2, now);
            ps.setString(3, runId);
            ps.setString(4, leaseOwner);
            ps.setInt(5, attempt);
        }) == 1;
    }

    @Override
    public boolean requestCancel(String runId, long now) {
        return update(AgentRunSql.REQUEST_CANCEL, ps -> {
            ps.setLong(1, now);
            ps.setString(2, runId);
        }) == 1;
    }

    @Override
    public boolean cancelQueued(String runId, long now) {
        return update(AgentRunSql.CANCEL_QUEUED, ps -> {
            ps.setLong(1, now);
            ps.setLong(2, now);
            ps.setString(3, runId);
        }) == 1;
    }

    @Override
    public boolean complete(
            String runId,
            String leaseOwner,
            int attempt,
            String outputMessageId,
            String usageJson,
            long now) {
        return update(AgentRunSql.COMPLETE, ps -> {
            ps.setString(1, outputMessageId);
            setNullableString(ps, 2, usageJson);
            ps.setLong(3, now);
            ps.setLong(4, now);
            ps.setString(5, runId);
            ps.setString(6, leaseOwner);
            ps.setInt(7, attempt);
        }) == 1;
    }

    @Override
    public boolean fail(
            String runId,
            String leaseOwner,
            int attempt,
            String errorCode,
            String errorMessage,
            String outputMessageId,
            String usageJson,
            long now) {
        return update(AgentRunSql.FAIL, ps -> {
            ps.setString(1, errorCode);
            setNullableString(ps, 2, errorMessage);
            setNullableString(ps, 3, outputMessageId);
            setNullableString(ps, 4, usageJson);
            ps.setLong(5, now);
            ps.setLong(6, now);
            ps.setString(7, runId);
            ps.setString(8, leaseOwner);
            ps.setInt(9, attempt);
        }) == 1;
    }

    @Override
    public boolean failQueued(
            String runId, String errorCode, String errorMessage, long now) {
        return update(AgentRunSql.FAIL_QUEUED, ps -> {
            ps.setString(1, errorCode);
            setNullableString(ps, 2, errorMessage);
            ps.setLong(3, now);
            ps.setLong(4, now);
            ps.setString(5, runId);
        }) == 1;
    }

    @Override
    public boolean cancelRunning(
            String runId,
            String leaseOwner,
            int attempt,
            String outputMessageId,
            String usageJson,
            long now) {
        return update(AgentRunSql.CANCEL_RUNNING, ps -> {
            setNullableString(ps, 1, outputMessageId);
            setNullableString(ps, 2, usageJson);
            ps.setLong(3, now);
            ps.setLong(4, now);
            ps.setString(5, runId);
            ps.setString(6, leaseOwner);
            ps.setInt(7, attempt);
        }) == 1;
    }

    @Override
    public boolean requeueExpired(
            String runId, String leaseOwner, int attempt, long now) {
        return update(AgentRunSql.REQUEUE_EXPIRED, ps -> {
            ps.setLong(1, now);
            ps.setString(2, runId);
            ps.setString(3, leaseOwner);
            ps.setInt(4, attempt);
            ps.setLong(5, now);
        }) == 1;
    }

    @Override
    public boolean failExpired(
            String runId,
            String leaseOwner,
            int attempt,
            String errorCode,
            String errorMessage,
            long now) {
        return update(AgentRunSql.FAIL_EXPIRED, ps -> {
            ps.setString(1, errorCode);
            setNullableString(ps, 2, errorMessage);
            ps.setLong(3, now);
            ps.setLong(4, now);
            ps.setString(5, runId);
            ps.setString(6, leaseOwner);
            ps.setInt(7, attempt);
            ps.setLong(8, now);
        }) == 1;
    }

    @Override
    public boolean releaseLease(String runId, String leaseOwner, int attempt, long now) {
        return update(AgentRunSql.RELEASE_LEASE, ps -> {
            ps.setLong(1, now);
            ps.setString(2, runId);
            ps.setString(3, leaseOwner);
            ps.setInt(4, attempt);
        }) == 1;
    }

    @Override
    public int deleteTerminalOlderThan(long cutoff, int batchSize) {
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException(
                    "batchSize 必须在 1.." + MAX_BATCH_SIZE + " 之间: " + batchSize);
        }
        try {
            List<String> ids = jdbcTemplate.queryForList(
                    AgentRunSql.SELECT_EXPIRED_TERMINAL_IDS, String.class, cutoff, batchSize);
            if (ids.isEmpty()) {
                return 0;
            }
            String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
            String sql = AgentRunSql.DELETE_BY_IDS_PREFIX + placeholders + ")";
            return jdbcTemplate.update(sql, ids.toArray());
        } catch (DataAccessException e) {
            throw new IllegalStateException("清理过期终态 run 失败", e);
        }
    }

    @Override
    public Long findOldestQueuedCreatedAt() {
        try {
            return jdbcTemplate.query(AgentRunSql.SELECT_OLDEST_QUEUED_CREATED_AT, rs -> {
                if (!rs.next()) {
                    return null;
                }
                long value = rs.getLong(1);
                return rs.wasNull() ? null : value;
            });
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询最老 QUEUED run 失败", e);
        }
    }

    @Override
    public List<AgentRunRecord> findExpiredRunning(long now, int limit) {
        try {
            return jdbcTemplate.query(
                    AgentRunSql.SELECT_EXPIRED_RUNNING, ROW_MAPPER, now, limit);
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询租约过期 run 失败", e);
        }
    }

    @Override
    public List<AgentRunRecord> findStaleQueued(long queuedBefore, int limit) {
        try {
            return jdbcTemplate.query(
                    AgentRunSql.SELECT_STALE_QUEUED, ROW_MAPPER, queuedBefore, limit);
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询滞留 QUEUED run 失败", e);
        }
    }

    @Override
    public boolean touchQueued(String runId, long now) {
        return update(AgentRunSql.TOUCH_QUEUED, ps -> {
            ps.setLong(1, now);
            ps.setString(2, runId);
        }) == 1;
    }

    @Override
    public boolean existsBySessionAndUser(String sessionId, String userId) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            return false;
        }
        try {
            List<Integer> rows = jdbcTemplate.queryForList(
                    AgentRunSql.EXISTS_BY_SESSION_AND_USER, Integer.class, sessionId, userId);
            return !rows.isEmpty();
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询会话归属失败", e);
        }
    }

    /** 单行查询封装：统一把数据访问异常转为带语义的运行时异常。 */
    private Optional<AgentRunRecord> queryOne(String sql, PreparedStatementSetter setter) {
        try {
            List<AgentRunRecord> rows = jdbcTemplate.query(sql, setter, ROW_MAPPER);
            return rows.stream().findFirst();
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询 run 记录失败", e);
        }
    }

    /** 单条更新封装：返回受影响行数。 */
    private int update(String sql, PreparedStatementSetter setter) {
        try {
            return jdbcTemplate.update(sql, setter);
        } catch (DataAccessException e) {
            throw new IllegalStateException("更新 run 状态失败", e);
        }
    }

    /** 按插入语句的占位符顺序绑定全部列。 */
    private static void bindInsert(PreparedStatement ps, AgentRunRecord run) throws SQLException {
        ps.setString(1, run.runId());
        ps.setString(2, run.sessionId());
        ps.setString(3, run.userId());
        ps.setString(4, run.status().name());
        setNullableString(ps, 5, run.status().activeKey());
        setNullableString(ps, 6, run.inputMessageId());
        setNullableString(ps, 7, run.outputMessageId());
        setNullableString(ps, 8, run.errorCode());
        setNullableString(ps, 9, run.errorMessage());
        ps.setInt(10, run.attempt());
        ps.setInt(11, run.maxAttempts());
        setNullableString(ps, 12, run.leaseOwner());
        setNullableLong(ps, 13, run.leaseUntil());
        ps.setInt(14, run.cancelRequested() ? 1 : 0);
        ps.setString(15, run.idempotencyKey());
        setNullableString(ps, 16, run.traceId());
        setNullableString(ps, 17, run.usageJson());
        ps.setLong(18, run.createdAt());
        setNullableLong(ps, 19, run.startedAt());
        setNullableLong(ps, 20, run.finishedAt());
        ps.setLong(21, run.updatedAt());
    }

    private static void setNullableString(PreparedStatement ps, int index, String value)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
