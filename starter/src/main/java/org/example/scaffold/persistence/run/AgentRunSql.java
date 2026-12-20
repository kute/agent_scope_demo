package org.example.scaffold.persistence.run;

/**
 * {@code agent_run} 表的 SQL 语句集中定义。
 *
 * <p>约定：
 * <ul>
 *   <li>所有 DML 语句集中在本类维护，不在 Store 方法内拼接 SQL；</li>
 *   <li>语句统一使用 {@code ?} 占位符，由 {@link java.sql.PreparedStatement} 绑定参数；</li>
 *   <li>状态流转一律使用单条 CAS 语句（{@code WHERE status=? [AND lease_owner=? AND attempt=?]}），
 *       通过受影响行数判断是否抢占成功；</li>
 *   <li>{@code active_key} 在活跃态写入 {@code 'ACTIVE'}，进入终态时清空为 {@code NULL}；
 *       唯一约束 {@code (session_id, active_key)} 保证单会话最多一个活跃 run。</li>
 * </ul>
 */
public final class AgentRunSql {

    private AgentRunSql() {
    }

    /** run 状态表名。 */
    public static final String TABLE_NAME = "agent_run";

    /** 活跃态在 {@code active_key} 列中的固定值。 */
    public static final String ACTIVE_KEY = org.example.scaffold.chat.run.RunStatus.ACTIVE_KEY;

    /** 启动时校验 run 表是否存在：只读、无参数。 */
    public static final String PROBE = """
            SELECT run_id
              FROM agent_run
             WHERE 1 = 0
            """;

    /** 查询列清单，供所有 SELECT 复用，避免列顺序漂移。 */
    private static final String COLUMNS = """
            run_id,
            session_id,
            user_id,
            status,
            input_message_id,
            output_message_id,
            error_code,
            error_message,
            attempt,
            max_attempts,
            lease_owner,
            lease_until,
            cancel_requested,
            idempotency_key,
            trace_id,
            usage_json,
            created_at,
            started_at,
            finished_at,
            updated_at
            """;

    /** 插入新 run：active_key 按状态写入 'ACTIVE' 或 NULL。 */
    public static final String INSERT = """
            INSERT INTO agent_run (
              run_id,
              session_id,
              user_id,
              status,
              active_key,
              input_message_id,
              output_message_id,
              error_code,
              error_message,
              attempt,
              max_attempts,
              lease_owner,
              lease_until,
              cancel_requested,
              idempotency_key,
              trace_id,
              usage_json,
              created_at,
              started_at,
              finished_at,
              updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    /** 按主键查询。 */
    public static final String SELECT_BY_ID =
            "SELECT " + COLUMNS + " FROM agent_run WHERE run_id = ?";

    /** 按 (user_id, idempotency_key) 查询，用于幂等重放。 */
    public static final String SELECT_BY_IDEMPOTENCY =
            "SELECT " + COLUMNS
                    + " FROM agent_run WHERE user_id = ? AND idempotency_key = ?";

    /** 查询会话当前活跃 run。 */
    public static final String SELECT_ACTIVE_BY_SESSION =
            "SELECT " + COLUMNS
                    + " FROM agent_run WHERE session_id = ? AND active_key = ?";

    /** 查询用户全部活跃 run，按创建时间升序。 */
    public static final String SELECT_ACTIVE_BY_USER =
            "SELECT " + COLUMNS
                    + " FROM agent_run WHERE user_id = ? AND active_key = ?"
                    + " ORDER BY created_at ASC";

    /** CAS：QUEUED -> RUNNING，attempt + 1 并写入租约。 */
    public static final String MARK_RUNNING = """
            UPDATE agent_run
               SET status = 'RUNNING',
                   attempt = attempt + 1,
                   lease_owner = ?,
                   lease_until = ?,
                   started_at = COALESCE(started_at, ?),
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'QUEUED'
               AND attempt < max_attempts
            """;

    /** CAS：续租，校验 lease_owner + attempt。 */
    public static final String RENEW_LEASE = """
            UPDATE agent_run
               SET lease_until = ?,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
               AND lease_owner = ?
               AND attempt = ?
            """;

    /** CAS：为 RUNNING run 写入取消请求标记（重复请求幂等）。 */
    public static final String REQUEST_CANCEL = """
            UPDATE agent_run
               SET cancel_requested = 1,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
            """;

    /** CAS：QUEUED -> CANCELLED。 */
    public static final String CANCEL_QUEUED = """
            UPDATE agent_run
               SET status = 'CANCELLED',
                   active_key = NULL,
                   lease_owner = NULL,
                   lease_until = NULL,
                   finished_at = ?,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'QUEUED'
            """;

    /** CAS：RUNNING -> COMPLETED，要求未收到取消请求。 */
    public static final String COMPLETE = """
            UPDATE agent_run
               SET status = 'COMPLETED',
                   active_key = NULL,
                   output_message_id = ?,
                   usage_json = ?,
                   lease_owner = NULL,
                   lease_until = NULL,
                   finished_at = ?,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
               AND lease_owner = ?
               AND attempt = ?
               AND cancel_requested = 0
            """;

    /** CAS：RUNNING -> FAILED，要求未收到取消请求。 */
    public static final String FAIL = """
            UPDATE agent_run
               SET status = 'FAILED',
                   active_key = NULL,
                   error_code = ?,
                   error_message = ?,
                   output_message_id = ?,
                   usage_json = ?,
                   lease_owner = NULL,
                   lease_until = NULL,
                   finished_at = ?,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
               AND lease_owner = ?
               AND attempt = ?
               AND cancel_requested = 0
            """;

    /** CAS：QUEUED -> FAILED，用于入队失败等未开始执行的失败。 */
    public static final String FAIL_QUEUED = """
            UPDATE agent_run
               SET status = 'FAILED',
                   active_key = NULL,
                   error_code = ?,
                   error_message = ?,
                   lease_owner = NULL,
                   lease_until = NULL,
                   finished_at = ?,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'QUEUED'
            """;

    /** CAS：RUNNING -> CANCELLED。 */
    public static final String CANCEL_RUNNING = """
            UPDATE agent_run
               SET status = 'CANCELLED',
                   active_key = NULL,
                   output_message_id = ?,
                   usage_json = ?,
                   lease_owner = NULL,
                   lease_until = NULL,
                   finished_at = ?,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
               AND lease_owner = ?
               AND attempt = ?
            """;

    /** CAS：租约过期的 RUNNING -> QUEUED，保留活跃标记与 attempt。 */
    public static final String REQUEUE_EXPIRED = """
            UPDATE agent_run
               SET status = 'QUEUED',
                   lease_owner = NULL,
                   lease_until = NULL,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
               AND lease_owner = ?
               AND attempt = ?
               AND lease_until IS NOT NULL
               AND lease_until < ?
            """;

    /** CAS：租约过期且达到最大次数的 RUNNING -> FAILED。 */
    public static final String FAIL_EXPIRED = """
            UPDATE agent_run
               SET status = 'FAILED',
                   active_key = NULL,
                   error_code = ?,
                   error_message = ?,
                   lease_owner = NULL,
                   lease_until = NULL,
                   finished_at = ?,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
               AND lease_owner = ?
               AND attempt = ?
               AND lease_until IS NOT NULL
               AND lease_until < ?
            """;

    /** CAS：优雅下线或主动放弃执行时，将持有租约的 RUNNING 释放回 QUEUED（无过期条件）。 */
    public static final String RELEASE_LEASE = """
            UPDATE agent_run
               SET status = 'QUEUED',
                   lease_owner = NULL,
                   lease_until = NULL,
                   updated_at = ?
             WHERE run_id = ?
               AND status = 'RUNNING'
               AND lease_owner = ?
               AND attempt = ?
            """;

    /** 查询租约已过期的 RUNNING run，供 Reaper 对账回收。 */
    public static final String SELECT_EXPIRED_RUNNING = "SELECT " + COLUMNS
            + " FROM agent_run"
            + " WHERE status = 'RUNNING'"
            + " AND lease_until IS NOT NULL"
            + " AND lease_until < ?"
            + " ORDER BY lease_until ASC"
            + " LIMIT ?";

    /** 查询滞留超过阈值的 QUEUED run，供 Reaper 重新投递命令。 */
    public static final String SELECT_STALE_QUEUED = "SELECT " + COLUMNS
            + " FROM agent_run"
            + " WHERE status = 'QUEUED'"
            + " AND updated_at <= ?"
            + " ORDER BY created_at ASC"
            + " LIMIT ?";

    /** 查询最老 QUEUED run 的创建时间（无排队任务时返回 NULL），用于指标。 */
    public static final String SELECT_OLDEST_QUEUED_CREATED_AT =
            "SELECT MIN(created_at) FROM agent_run WHERE status = 'QUEUED'";

    /** 查询超过保留窗口的终态 run 标识（仅终态，不含活跃态），供分批清理。 */
    public static final String SELECT_EXPIRED_TERMINAL_IDS =
            "SELECT run_id FROM agent_run"
                    + " WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')"
                    + " AND finished_at IS NOT NULL"
                    + " AND finished_at < ?"
                    + " ORDER BY finished_at ASC"
                    + " LIMIT ?";

    /** 按标识批量删除的前缀，后缀由 Store 根据批大小拼接占位符。 */
    public static final String DELETE_BY_IDS_PREFIX =
            "DELETE FROM agent_run WHERE run_id IN (";

    /** 刷新滞留 QUEUED run 的 updated_at，用于 Reaper 重发命令节流。 */
    public static final String TOUCH_QUEUED = """
            UPDATE agent_run
               SET updated_at = ?
             WHERE run_id = ?
               AND status = 'QUEUED'
            """;

    /** 判断会话是否归属于指定用户（存在至少一条 run 记录）。 */
    public static final String EXISTS_BY_SESSION_AND_USER =
            "SELECT 1 FROM agent_run WHERE session_id = ? AND user_id = ? LIMIT 1";
}
