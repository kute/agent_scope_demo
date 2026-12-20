package org.example.scaffold.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 管理后台查询服务：跨用户会话管理、对话历史、用户权限与运行统计。
 *
 * <p>与面向终端用户的 {@code ChatSessionStore} 不同，这里的查询不按用户过滤，用于运维视角；
 * 所有接口都受 {@code /api/admin/**} 令牌保护。
 *
 * <p>对话历史正文经 {@link SensitiveTextCipher} 解密；单条解密失败时降级为占位文案，
 * 避免一条历史脏数据导致整个管理页不可用。
 */
@Slf4j
public class AdminQueryService {

    private static final String LIST_SESSIONS = """
            SELECT r.session_id,
                   MIN(r.user_id) AS user_id,
                   COUNT(*) AS run_count,
                   MAX(r.created_at) AS last_active_at,
                   SUM(CASE WHEN r.status IN ('QUEUED', 'RUNNING') THEN 1 ELSE 0 END) AS active_count
            FROM agent_run r
            GROUP BY r.session_id
            ORDER BY last_active_at DESC
            LIMIT ? OFFSET ?
            """;

    private static final String LIST_MESSAGES = """
            SELECT message_id, session_id, run_id, role, content_encrypted, created_at
            FROM conversation_message
            WHERE session_id = ?
            ORDER BY created_at ASC
            LIMIT ?
            """;

    private static final String DELETE_MESSAGES =
            "DELETE FROM conversation_message WHERE session_id = ?";

    private static final String DELETE_RUNS = "DELETE FROM agent_run WHERE session_id = ?";

    private static final String LIST_PERMISSIONS = """
            SELECT user_id, session_id, mode, permission_data, updated_at
            FROM agentscope_permission_state
            ORDER BY updated_at DESC
            LIMIT ?
            """;

    private static final String UPDATE_PERMISSION = """
            UPDATE agentscope_permission_state
            SET mode = ?, permission_data = ?, updated_at = ?
            WHERE user_id = ? AND session_id = ?
            """;

    private static final String RUN_STATUS_COUNTS =
            "SELECT status, COUNT(*) AS total FROM agent_run GROUP BY status";

    private static final String MESSAGE_COUNT = "SELECT COUNT(*) FROM conversation_message";

    private static final String SESSION_COUNT =
            "SELECT COUNT(DISTINCT session_id) FROM agent_run";

    private final JdbcTemplate jdbcTemplate;
    private final SensitiveTextCipher cipher;

    /**
     * 创建查询服务。
     *
     * @param jdbcTemplate JDBC 模板
     * @param cipher       消息正文加解密组件
     */
    public AdminQueryService(JdbcTemplate jdbcTemplate, SensitiveTextCipher cipher) {
        this.jdbcTemplate = jdbcTemplate;
        this.cipher = cipher;
    }

    /** 跨用户会话列表（按最近活跃倒序）。 */
    public List<SessionRow> sessions(int limit, int offset) {
        return jdbcTemplate.query(
                LIST_SESSIONS,
                (rs, rowNum) -> new SessionRow(
                        rs.getString("session_id"),
                        rs.getString("user_id"),
                        rs.getLong("run_count"),
                        rs.getLong("last_active_at"),
                        rs.getLong("active_count")),
                limit,
                offset);
    }

    /** 指定会话的对话历史（正序）。 */
    public List<MessageRow> messages(String sessionId, int limit) {
        return jdbcTemplate.query(
                LIST_MESSAGES,
                (rs, rowNum) -> new MessageRow(
                        rs.getString("message_id"),
                        rs.getString("session_id"),
                        rs.getString("run_id"),
                        rs.getString("role"),
                        decryptQuietly(rs.getString("message_id"), rs.getString("content_encrypted")),
                        rs.getLong("created_at")),
                sessionId,
                limit);
    }

    /** 删除会话（消息 + run 记录）。 */
    public void deleteSession(String sessionId) {
        jdbcTemplate.update(DELETE_MESSAGES, sessionId);
        jdbcTemplate.update(DELETE_RUNS, sessionId);
    }

    /** 用户权限状态列表。 */
    public List<PermissionRow> permissions(int limit) {
        return jdbcTemplate.query(
                LIST_PERMISSIONS,
                (rs, rowNum) -> new PermissionRow(
                        rs.getString("user_id"),
                        rs.getString("session_id"),
                        rs.getString("mode"),
                        rs.getString("permission_data"),
                        rs.getLong("updated_at")),
                limit);
    }

    /**
     * 更新权限模式与权限数据。
     *
     * @return 是否命中记录
     */
    public boolean updatePermission(String userId, String sessionId, String mode, String permissionData) {
        return jdbcTemplate.update(
                UPDATE_PERMISSION, mode, permissionData, System.currentTimeMillis(), userId, sessionId) > 0;
    }

    /** 运行统计：各状态 run 数、会话数与消息数。 */
    public Map<String, Object> runStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        jdbcTemplate.query(RUN_STATUS_COUNTS, rs -> {
            byStatus.put(rs.getString("status"), rs.getLong("total"));
        });
        stats.put("runsByStatus", byStatus);
        stats.put("sessions", jdbcTemplate.queryForObject(SESSION_COUNT, Long.class));
        stats.put("messages", jdbcTemplate.queryForObject(MESSAGE_COUNT, Long.class));
        return stats;
    }

    /** 解密失败时降级为占位文案，不抛出，避免单条脏数据拖垮管理页。 */
    private String decryptQuietly(String messageId, String cipherText) {
        try {
            String plain = cipher.decrypt(cipherText);
            return plain == null ? "" : plain;
        } catch (RuntimeException e) {
            log.warn("[admin] 历史消息解密失败：messageId={}，error={}",
                    messageId, e.getClass().getSimpleName());
            return "（解密失败：密钥与写入时不一致）";
        }
    }

    /**
     * 会话行。
     *
     * @param sessionId    会话标识
     * @param userId       用户标识
     * @param runCount     run 数量
     * @param lastActiveAt 最近活跃时间（epoch 毫秒）
     * @param activeCount  活跃 run 数量
     */
    public record SessionRow(
            String sessionId, String userId, long runCount, long lastActiveAt, long activeCount) {
    }

    /**
     * 消息行。
     *
     * @param messageId 消息标识
     * @param sessionId 会话标识
     * @param runId     所属 run
     * @param role      角色
     * @param content   解密后的正文
     * @param createdAt 创建时间（epoch 毫秒）
     */
    public record MessageRow(
            String messageId, String sessionId, String runId, String role, String content, long createdAt) {
    }

    /**
     * 权限行。
     *
     * @param userId         用户标识
     * @param sessionId      会话标识
     * @param mode           权限模式
     * @param permissionData 权限数据 JSON
     * @param updatedAt      更新时间（epoch 毫秒）
     */
    public record PermissionRow(
            String userId, String sessionId, String mode, String permissionData, long updatedAt) {
    }
}
