package org.example.scaffold.persistence.session;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 会话聚合查询与删除的 JDBC 实现：列表来自 {@code agent_run} 聚合，标题来自 {@code conversation_message}。
 *
 * <p>约定：
 * <ul>
 *   <li>SQL 集中在 {@link ChatSessionSql}，全部使用 {@code ?} 占位符；</li>
 *   <li>标题读取时经 {@link SensitiveTextCipher} 解密，异常与日志不输出正文；</li>
 *   <li>构造时校验 run 表与消息表存在，缺表快速失败并提示执行初始化脚本。</li>
 * </ul>
 */
public class JdbcChatSessionStore implements ChatSessionStore {

    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    /** 单页最大条数，防止调用方传入过大 limit 拖垮数据库与内存。 */
    public static final int MAX_PAGE_SIZE = 200;

    private final JdbcTemplate jdbcTemplate;
    private final SensitiveTextCipher cipher;

    /**
     * 创建会话存储并校验表结构。
     *
     * @param jdbcTemplate Spring JDBC 模板
     * @param cipher       正文加解密组件，不能为空；未配置密钥时在首次读取标题时报错
     */
    public JdbcChatSessionStore(JdbcTemplate jdbcTemplate, SensitiveTextCipher cipher) {
        if (jdbcTemplate == null) {
            throw new IllegalArgumentException("jdbcTemplate 不能为空");
        }
        if (cipher == null) {
            throw new IllegalArgumentException("消息正文加解密组件不能为空");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.cipher = cipher;
        verifyTable();
    }

    /** 启动校验 run 表与消息表存在，避免运行期才发现缺表。 */
    private void verifyTable() {
        try {
            jdbcTemplate.query(ChatSessionSql.PROBE_RUN, rs -> null);
            jdbcTemplate.query(ChatSessionSql.PROBE_MESSAGE, rs -> null);
        } catch (DataAccessException e) {
            throw new IllegalStateException(
                    "会话依赖的 run 表或消息表未初始化。" + SCHEMA_HINT, e);
        }
    }

    @Override
    public List<ChatSessionRecord> listByUser(String userId, int limit, long offset) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException(
                    "limit 必须在 1.." + MAX_PAGE_SIZE + " 之间: " + limit);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset 不能为负数: " + offset);
        }
        List<SessionRow> rows;
        try {
            rows = jdbcTemplate.query(
                    ChatSessionSql.LIST_BY_USER,
                    (rs, rowNum) -> new SessionRow(
                            rs.getString("session_id"),
                            rs.getLong("last_active_at"),
                            rs.getString("active_run_id")),
                    RunStatus.ACTIVE_KEY,
                    userId,
                    limit,
                    offset);
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询会话列表失败", e);
        }
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, String> titles = loadTitles(
                rows.stream().map(SessionRow::sessionId).toList());
        List<ChatSessionRecord> records = new ArrayList<>(rows.size());
        for (SessionRow row : rows) {
            records.add(new ChatSessionRecord(
                    row.sessionId(), row.lastActiveAt(), row.activeRunId(),
                    titles.get(row.sessionId())));
        }
        return List.copyOf(records);
    }

    @Override
    public void deleteBySessionAndUser(String sessionId, String userId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        try {
            // 先清理消息再清理 run：活跃 run 已由业务层拦截，此处只会删除终态 run。
            jdbcTemplate.update(
                    ChatSessionSql.DELETE_MESSAGES_BY_SESSION_AND_USER, sessionId, userId);
            jdbcTemplate.update(
                    ChatSessionSql.DELETE_TERMINAL_RUNS_BY_SESSION_AND_USER, sessionId, userId);
        } catch (DataAccessException e) {
            throw new IllegalStateException("删除会话数据失败", e);
        }
    }

    /** 批量读取会话标题（最早一条用户消息），返回 {@code sessionId -> 明文标题}。 */
    private Map<String, String> loadTitles(List<String> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(sessionIds.size(), "?"));
        String sql = ChatSessionSql.FIRST_USER_MESSAGE_BY_SESSIONS_PREFIX
                + placeholders
                + ChatSessionSql.FIRST_USER_MESSAGE_BY_SESSIONS_SUFFIX;
        List<TitleRow> rows;
        try {
            rows = jdbcTemplate.query(
                    sql,
                    (rs, rowNum) -> new TitleRow(
                            rs.getString("session_id"),
                            rs.getString("message_id"),
                            rs.getString("content_encrypted")),
                    sessionIds.toArray());
        } catch (DataAccessException e) {
            throw new IllegalStateException("查询会话标题失败", e);
        }
        // 同一会话存在相同创建时间的多条消息时保留第一条，标题保持稳定。
        Map<String, String> titles = new LinkedHashMap<>();
        for (TitleRow row : rows) {
            titles.putIfAbsent(row.sessionId(), decrypt(row.messageId(), row.cipherText()));
        }
        return titles;
    }

    /** 解密失败时补充 messageId 上下文，但不记录正文。 */
    private String decrypt(String messageId, String cipherText) {
        try {
            return cipher.decrypt(cipherText);
        } catch (RuntimeException e) {
            throw new IllegalStateException("解密会话标题失败: messageId=" + messageId, e);
        }
    }

    /** 会话聚合行：不含正文。 */
    private record SessionRow(String sessionId, long lastActiveAt, String activeRunId) {
    }

    /** 标题行：{@code content_encrypted} 为 {@code ENC1:} 密文。 */
    private record TitleRow(String sessionId, String messageId, String cipherText) {
    }
}
