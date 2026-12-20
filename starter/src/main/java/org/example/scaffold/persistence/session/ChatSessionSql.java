package org.example.scaffold.persistence.session;

/**
 * 会话（session）聚合查询与删除的 SQL 语句集中定义。
 *
 * <p>会话本身没有独立表：会话由 {@code agent_run} 的 {@code session_id} 隐式构成，
 * 因此列表按 {@code (user_id, session_id)} 聚合 run 得到，标题取会话内最早一条用户消息。
 *
 * <p>约定：
 * <ul>
 *   <li>所有 DML 语句集中在本类维护，不在 Store 方法内拼接业务 SQL；</li>
 *   <li>语句统一使用 {@code ?} 占位符，由 {@link java.sql.PreparedStatement} 绑定参数；</li>
 *   <li>仅动态拼接 {@code IN (?, ?, ...)} 的占位符个数，不拼接任何取值。</li>
 * </ul>
 */
public final class ChatSessionSql {

    private ChatSessionSql() {
    }

    /** 启动时校验 run 表存在：只读、无参数。 */
    public static final String PROBE_RUN = """
            SELECT session_id
              FROM agent_run
             WHERE 1 = 0
            """;

    /** 启动时校验消息表存在：只读、无参数。 */
    public static final String PROBE_MESSAGE = """
            SELECT session_id
              FROM conversation_message
             WHERE 1 = 0
            """;

    /**
     * 会话列表：按用户聚合 run，取最近一次 run 创建时间与当前活跃 run 标识。
     *
     * <p>参数顺序：{@code active_key, user_id, limit, offset}；{@code active_key} 绑定
     * {@link org.example.scaffold.chat.run.RunStatus#ACTIVE_KEY}。
     */
    public static final String LIST_BY_USER = """
            SELECT session_id,
                   MAX(created_at) AS last_active_at,
                   MAX(CASE WHEN active_key = ? THEN run_id END) AS active_run_id
              FROM agent_run
             WHERE user_id = ?
             GROUP BY session_id
             ORDER BY MAX(created_at) DESC
             LIMIT ? OFFSET ?
            """;

    /**
     * 批量查询会话标题（最早一条用户消息）的前缀，后缀由 Store 按会话个数拼接 {@code IN} 占位符。
     *
     * <p>完整语句形如：
     * <pre>
     * SELECT m.session_id, m.message_id, m.content_encrypted
     *   FROM conversation_message m
     *   INNER JOIN (
     *       SELECT session_id, MIN(created_at) AS first_created_at
     *         FROM conversation_message
     *        WHERE role = 'USER' AND session_id IN (?, ?, ...)
     *        GROUP BY session_id
     *   ) f ON m.session_id = f.session_id AND m.created_at = f.first_created_at
     *  WHERE m.role = 'USER'
     * </pre>
     */
    public static final String FIRST_USER_MESSAGE_BY_SESSIONS_PREFIX = """
            SELECT m.session_id,
                   m.message_id,
                   m.content_encrypted
              FROM conversation_message m
              INNER JOIN (
                  SELECT session_id, MIN(created_at) AS first_created_at
                    FROM conversation_message
                   WHERE role = 'USER'
                     AND session_id IN (
            """;

    /** {@link #FIRST_USER_MESSAGE_BY_SESSIONS_PREFIX} 的固定后缀。 */
    public static final String FIRST_USER_MESSAGE_BY_SESSIONS_SUFFIX = """
            )
                   GROUP BY session_id
              ) f ON m.session_id = f.session_id AND m.created_at = f.first_created_at
             WHERE m.role = 'USER'
            """;

    /** 删除会话下的全部消息（按会话与归属用户限定）。 */
    public static final String DELETE_MESSAGES_BY_SESSION_AND_USER =
            "DELETE FROM conversation_message WHERE session_id = ? AND user_id = ?";

    /** 删除会话下的终态 run（活跃 run 由业务层先行拦截，不会被此语句删除）。 */
    public static final String DELETE_TERMINAL_RUNS_BY_SESSION_AND_USER =
            "DELETE FROM agent_run"
                    + " WHERE session_id = ? AND user_id = ? AND active_key IS NULL";
}
