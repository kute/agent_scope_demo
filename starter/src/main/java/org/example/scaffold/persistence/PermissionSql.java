package org.example.scaffold.persistence;

/**
 * 权限状态表的 SQL 语句集中定义。
 *
 * <p>约定：
 * <ul>
 *   <li>所有 DML 语句集中在本类维护，不在方法内拼接 SQL；</li>
 *   <li>语句统一使用 {@code ?} 占位符，由 {@link java.sql.PreparedStatement} 绑定参数；</li>
 *   <li>建表等 DDL 属于部署期初始化，放在 {@code resources/db/schema-*.sql} 中，由部署方执行。</li>
 * </ul>
 */
public final class PermissionSql {

    private PermissionSql() {
    }

    /** 会话权限状态表名。 */
    public static final String TABLE_NAME = "agentscope_permission_state";

    /** 读取指定会话的权限状态 JSON。 */
    public static final String SELECT_BY_SESSION = """
            SELECT permission_data
              FROM agentscope_permission_state
             WHERE user_id = ?
               AND session_id = ?
            """;

    /** 新增权限状态。 */
    public static final String INSERT = """
            INSERT INTO agentscope_permission_state
                (user_id, session_id, mode, permission_data, updated_at)
            VALUES (?, ?, ?, ?, ?)
            """;

    /** 覆盖已有权限状态。 */
    public static final String UPDATE = """
            UPDATE agentscope_permission_state
               SET mode = ?,
                   permission_data = ?,
                   updated_at = ?
             WHERE user_id = ?
               AND session_id = ?
            """;

    /** 判断指定会话是否已持久化权限状态。 */
    public static final String EXISTS_BY_SESSION = """
            SELECT 1
              FROM agentscope_permission_state
             WHERE user_id = ?
               AND session_id = ?
            """;

    /** 删除指定会话的权限状态。 */
    public static final String DELETE_BY_SESSION = """
            DELETE FROM agentscope_permission_state
             WHERE user_id = ?
               AND session_id = ?
            """;

    /** 列出指定用户下已持久化权限状态的会话 ID。 */
    public static final String SELECT_SESSION_IDS = """
            SELECT session_id
              FROM agentscope_permission_state
             WHERE user_id = ?
             ORDER BY session_id
            """;

    /**
     * 启动时校验权限表是否已初始化：只读、无参数。
     *
     * <p>这里显式引用 {@code user_id} 列，既校验表是否存在，也校验表结构是否为当前版本；
     * 旧版 {@code user_key} 结构会在此处快速失败，并给出迁移提示。
     */
    public static final String PROBE = """
            SELECT user_id
              FROM agentscope_permission_state
             WHERE 1 = 0
            """;

    /**
     * 启动时探测旧版表结构（列名为 {@code user_key}）。
     *
     * <p>仅用于在启动失败时给出迁移提示，不会修改表结构。
     */
    public static final String LEGACY_PROBE = """
            SELECT user_key
              FROM agentscope_permission_state
             WHERE 1 = 0
            """;
}
