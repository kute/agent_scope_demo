package org.example.scaffold.persistence.message;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * {@code conversation_message} 表的 JDBC 实现：正文经 {@link SensitiveTextCipher} 加解密。
 *
 * <p>约定：
 * <ul>
 *   <li>SQL 集中在 {@link MessageSql}，全部使用 {@code ?} 占位符；</li>
 *   <li>落库只写入 {@code ENC1:} 密文，日志与异常不输出正文；</li>
 *   <li>构造时校验表存在，缺表快速失败并提示执行初始化脚本；</li>
 *   <li>支持游标分页：按 {@code (created_at, message_id)} 倒序，同一时间戳下用消息标识破除歧义。</li>
 * </ul>
 */
public class JdbcConversationMessageStore implements ConversationMessageStore {

    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    /** 单页最大条数，防止调用方传入过大 limit 拖垮数据库与内存。 */
    public static final int MAX_PAGE_SIZE = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final SensitiveTextCipher cipher;
    private final RowMapper<ConversationMessage> rowMapper;

    /**
     * 创建消息存储并校验表结构。
     *
     * @param jdbcTemplate Spring JDBC 模板
     * @param cipher       正文加解密组件，不能为空；未配置密钥时在首次加解密时报错
     */
    public JdbcConversationMessageStore(
            JdbcTemplate jdbcTemplate, SensitiveTextCipher cipher) {
        if (jdbcTemplate == null) {
            throw new IllegalArgumentException("jdbcTemplate 不能为空");
        }
        if (cipher == null) {
            throw new IllegalArgumentException("消息正文加解密组件不能为空");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.cipher = cipher;
        this.rowMapper = (rs, rowNum) -> new ConversationMessage(
                rs.getString("message_id"),
                rs.getString("session_id"),
                rs.getString("run_id"),
                rs.getString("user_id"),
                rs.getString("role"),
                decrypt(rs.getString("message_id"), rs.getString("content_encrypted")),
                rs.getString("content_type"),
                rs.getString("metadata_json"),
                rs.getLong("created_at"));
        verifyTable();
    }

    /** 启动校验消息表存在，避免运行期才发现缺表。 */
    private void verifyTable() {
        try {
            jdbcTemplate.query(MessageSql.PROBE, rs -> null);
        } catch (DataAccessException e) {
            throw new IllegalStateException(
                    "消息表未初始化: " + MessageSql.TABLE_NAME + "。" + SCHEMA_HINT, e);
        }
    }

    @Override
    public void save(ConversationMessage message) {
        if (message == null) {
            throw new IllegalArgumentException("消息不能为空");
        }
        String encrypted = cipher.encrypt(message.content());
        if (encrypted == null) {
            throw new IllegalArgumentException("消息正文加密结果为空");
        }
        try {
            jdbcTemplate.update(MessageSql.INSERT, ps -> bindInsert(ps, message, encrypted));
        } catch (DataAccessException e) {
            throw new IllegalStateException("保存会话消息失败", e);
        }
    }

    @Override
    public Optional<ConversationMessage> findById(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            return Optional.empty();
        }
        try {
            List<ConversationMessage> rows =
                    jdbcTemplate.query(MessageSql.SELECT_BY_ID, rowMapper, messageId);
            return rows.stream().findFirst();
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询会话消息失败", e);
        }
    }

    @Override
    public List<ConversationMessage> listBySession(
            String sessionId, Long beforeCreatedAt, String beforeMessageId, int limit) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException(
                    "limit 必须在 1.." + MAX_PAGE_SIZE + " 之间: " + limit);
        }
        boolean hasTime = beforeCreatedAt != null;
        boolean hasId = beforeMessageId != null && !beforeMessageId.isBlank();
        if (hasTime != hasId) {
            throw new IllegalArgumentException(
                    "游标 beforeCreatedAt 与 beforeMessageId 必须同时提供或同时为空");
        }
        try {
            if (!hasTime) {
                return jdbcTemplate.query(
                        MessageSql.SELECT_LATEST_BY_SESSION, rowMapper, sessionId, limit);
            }
            return jdbcTemplate.query(
                    MessageSql.SELECT_BEFORE_BY_SESSION,
                    rowMapper,
                    sessionId,
                    beforeCreatedAt,
                    beforeCreatedAt,
                    beforeMessageId,
                    limit);
        } catch (DataAccessException e) {
            throw new IllegalStateException("分页查询会话消息失败", e);
        }
    }

    @Override
    public int deleteOlderThan(long cutoff, int batchSize) {
        if (batchSize < 1 || batchSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException(
                    "batchSize 必须在 1.." + MAX_PAGE_SIZE + " 之间: " + batchSize);
        }
        try {
            List<String> ids = jdbcTemplate.queryForList(
                    MessageSql.SELECT_EXPIRED_IDS, String.class, cutoff, batchSize);
            if (ids.isEmpty()) {
                return 0;
            }
            String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
            String sql = MessageSql.DELETE_BY_IDS_PREFIX + placeholders + ")";
            return jdbcTemplate.update(sql, ids.toArray());
        } catch (DataAccessException e) {
            throw new IllegalStateException("清理过期会话消息失败", e);
        }
    }

    /** 解密失败时补充 messageId 上下文，但不记录正文。 */
    private String decrypt(String messageId, String cipherText) {
        try {
            return cipher.decrypt(cipherText);
        } catch (RuntimeException e) {
            throw new IllegalStateException(
                    "解密会话消息失败: messageId=" + messageId, e);
        }
    }

    /** 按插入语句占位符顺序绑定列。 */
    private static void bindInsert(
            PreparedStatement ps, ConversationMessage message, String encrypted)
            throws SQLException {
        ps.setString(1, message.messageId());
        ps.setString(2, message.sessionId());
        setNullableString(ps, 3, message.runId());
        ps.setString(4, message.userId());
        ps.setString(5, message.role());
        ps.setString(6, encrypted);
        ps.setString(7, message.contentType());
        setNullableString(ps, 8, message.metadataJson());
        ps.setLong(9, message.createdAt());
    }

    private static void setNullableString(PreparedStatement ps, int index, String value)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }
}
