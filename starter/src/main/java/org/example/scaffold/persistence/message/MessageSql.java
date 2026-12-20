package org.example.scaffold.persistence.message;

/**
 * {@code conversation_message} 表的 SQL 语句集中定义。
 *
 * <p>约定：
 * <ul>
 *   <li>所有 DML 语句集中在本类维护，统一使用 {@code ?} 占位符；</li>
 *   <li>查询列顺序与 {@code JdbcConversationMessageStore} 行映射保持一致；</li>
 *   <li>历史分页按 {@code (created_at DESC, message_id DESC)} 排序，游标条件使用
 *       {@code (created_at < ? OR (created_at = ? AND message_id < ?))}，兼容 SQLite 与 MySQL。</li>
 * </ul>
 */
public final class MessageSql {

    private MessageSql() {
    }

    /** 会话消息表名。 */
    public static final String TABLE_NAME = "conversation_message";

    /** 启动时校验消息表是否存在：只读、无参数。 */
    public static final String PROBE = """
            SELECT message_id
              FROM conversation_message
             WHERE 1 = 0
            """;

    /** 查询列清单，避免各 SELECT 列顺序漂移。 */
    private static final String COLUMNS = """
            message_id,
            session_id,
            run_id,
            user_id,
            role,
            content_encrypted,
            content_type,
            metadata_json,
            created_at
            """;

    /** 插入一条消息（content_encrypted 为 ENC1 密文）。 */
    public static final String INSERT = """
            INSERT INTO conversation_message (
              message_id,
              session_id,
              run_id,
              user_id,
              role,
              content_encrypted,
              content_type,
              metadata_json,
              created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    /** 按主键查询。 */
    public static final String SELECT_BY_ID =
            "SELECT " + COLUMNS + " FROM conversation_message WHERE message_id = ?";

    /** 查询会话最新一页消息（倒序）。 */
    public static final String SELECT_LATEST_BY_SESSION = "SELECT " + COLUMNS
            + " FROM conversation_message"
            + " WHERE session_id = ?"
            + " ORDER BY created_at DESC, message_id DESC"
            + " LIMIT ?";

    /** 查询超过保留窗口的消息标识（按创建时间升序），供分批清理。 */
    public static final String SELECT_EXPIRED_IDS =
            "SELECT message_id FROM conversation_message"
                    + " WHERE created_at < ?"
                    + " ORDER BY created_at ASC"
                    + " LIMIT ?";

    /** 按标识批量删除的前缀，后缀由 Store 根据批大小拼接占位符。 */
    public static final String DELETE_BY_IDS_PREFIX =
            "DELETE FROM conversation_message WHERE message_id IN (";

    /** 按 (created_at, message_id) 游标查询会话更早一页消息（倒序，游标本身不包含）。 */
    public static final String SELECT_BEFORE_BY_SESSION = "SELECT " + COLUMNS
            + " FROM conversation_message"
            + " WHERE session_id = ?"
            + " AND (created_at < ? OR (created_at = ? AND message_id < ?))"
            + " ORDER BY created_at DESC, message_id DESC"
            + " LIMIT ?";
}
