package org.example.scaffold.persistence;

import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.util.JsonUtils;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.permission.ChatPermissionLevel;

/**
 * 基于 JDBC 的 {@link PermissionStateStore} 实现，支持 SQLite / MySQL / PostgreSQL / H2。
 *
 * <p>表 {@code agentscope_permission_state} 以 {@code (user_id, session_id)} 为主键，
 * {@code mode} 列保存权限模式便于运维查询，{@code permission_data} 列保存完整
 * {@link PermissionContextState} 的 JSON（模式 + 规则 + 工作目录），
 * {@code chat_level} 列保存聊天页显式选择的权限档位。
 *
 * <p>设计约定：
 * <ul>
 *   <li>SQL 全部集中在 {@link PermissionSql}，方法内不做字符串拼接，统一使用占位符绑定参数；</li>
 *   <li>建表由部署方执行 {@code db/schema-*.sql}，本类只在启动时校验表是否存在，缺失时快速失败并给出指引；</li>
 *   <li>写入采用“先 UPDATE，未命中再 INSERT”的通用写法（事务包裹），不依赖各数据库私有的 upsert 语法。</li>
 *   <li>{@code chat_level} 是后续新增的列：启动时探测，缺失时仅告警并降级（档位按规则推导），
 *       不阻断启动，避免旧库未迁移就无法使用。</li>
 * </ul>
 */
@Slf4j
public class JdbcPermissionStateStore implements PermissionStateStore {

    /** 初始化脚本的 classpath 路径说明，仅用于异常提示。 */
    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    /** 旧库补列的迁移语句提示。 */
    private static final String CHAT_LEVEL_MIGRATION_HINT =
            "ALTER TABLE agentscope_permission_state ADD COLUMN chat_level VARCHAR(16)";

    private final DataSource dataSource;
    /** 权限表是否包含 chat_level 列；缺失时档位只按规则推导。 */
    private final boolean chatLevelSupported;

    public JdbcPermissionStateStore(DataSource dataSource) {
        this.dataSource = dataSource;
        verifyTable();
        this.chatLevelSupported = probeChatLevelColumn();
    }

    /** 启动时校验权限表已初始化，避免运行到一半才报“表不存在”。 */
    private void verifyTable() {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(PermissionSql.PROBE);
                ResultSet ignored = statement.executeQuery()) {
            // 能正常执行查询即代表表已存在。
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "权限状态表未初始化: " + PermissionSql.TABLE_NAME + "。" + SCHEMA_HINT, e);
        }
    }

    @Override
    public Optional<PermissionContextState> find(String userId, String sessionId) {
        validateSession(sessionId);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement(PermissionSql.SELECT_BY_SESSION)) {
            statement.setString(1, userKey(userId));
            statement.setString(2, sessionId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                PermissionContextState state = JsonUtils.getJsonCodec()
                        .fromJson(rs.getString(1), PermissionContextState.class);
                return Optional.of(state);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取权限状态失败, sessionId=" + sessionId, e);
        }
    }

    @Override
    public void save(String userId, String sessionId, PermissionContextState state) {
        validateSession(sessionId);
        if (state == null) {
            throw new IllegalArgumentException("权限状态不能为空");
        }
        String json = JsonUtils.getJsonCodec().toJson(state);
        String userKey = userKey(userId);
        long now = System.currentTimeMillis();
        try (Connection connection = dataSource.getConnection()) {
            boolean originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                if (update(connection, userKey, sessionId, state, json, now)) {
                    connection.commit();
                    return;
                }
                insert(connection, userKey, sessionId, state, json, now);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                rollbackQuietly(connection, e);
                if (e instanceof SQLException sqlException) {
                    throw new IllegalStateException(
                            "保存权限状态失败, sessionId=" + sessionId, sqlException);
                }
                throw (RuntimeException) e;
            } finally {
                restoreAutoCommitQuietly(connection, originalAutoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("保存权限状态失败, sessionId=" + sessionId, e);
        }
    }

    @Override
    public boolean exists(String userId, String sessionId) {
        validateSession(sessionId);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement(PermissionSql.EXISTS_BY_SESSION)) {
            statement.setString(1, userKey(userId));
            statement.setString(2, sessionId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("查询权限状态是否存在失败, sessionId=" + sessionId, e);
        }
    }

    @Override
    public void delete(String userId, String sessionId) {
        validateSession(sessionId);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement(PermissionSql.DELETE_BY_SESSION)) {
            statement.setString(1, userKey(userId));
            statement.setString(2, sessionId);
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("删除权限状态失败, sessionId=" + sessionId, e);
        }
    }

    @Override
    public Set<String> listSessionIds(String userId) {
        Set<String> result = new HashSet<>();
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement(PermissionSql.SELECT_SESSION_IDS)) {
            statement.setString(1, userKey(userId));
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getString(1));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("列出权限状态会话失败", e);
        }
    }

    @Override
    public Optional<ChatPermissionLevel> findChatLevel(String userId, String sessionId) {
        validateSession(sessionId);
        if (!chatLevelSupported) {
            return Optional.empty();
        }
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement(PermissionSql.SELECT_CHAT_LEVEL)) {
            statement.setString(1, userKey(userId));
            statement.setString(2, sessionId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return ChatPermissionLevel.tryFrom(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("读取权限档位失败, sessionId=" + sessionId, e);
        }
    }

    @Override
    public void saveChatLevel(String userId, String sessionId, ChatPermissionLevel level) {
        validateSession(sessionId);
        if (level == null) {
            throw new IllegalArgumentException("权限档位不能为空");
        }
        if (!chatLevelSupported) {
            log.debug("[permission] 权限表缺少 chat_level 列，跳过档位持久化：sessionId={}", sessionId);
            return;
        }
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement(PermissionSql.UPDATE_CHAT_LEVEL)) {
            statement.setString(1, level.value());
            statement.setLong(2, System.currentTimeMillis());
            statement.setString(3, userKey(userId));
            statement.setString(4, sessionId);
            int updated = statement.executeUpdate();
            if (updated == 0) {
                log.warn("[permission] 权限档位未写入：会话权限记录不存在，sessionId={}", sessionId);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("保存权限档位失败, sessionId=" + sessionId, e);
        }
    }

    @Override
    public void close() {
        // DataSource 由 Spring 容器统一管理，这里无需关闭。
    }

    /** 探测权限表是否包含 chat_level 列；缺失时告警并降级，不阻断启动。 */
    private boolean probeChatLevelColumn() {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(PermissionSql.PROBE_CHAT_LEVEL);
                ResultSet ignored = statement.executeQuery()) {
            return true;
        } catch (SQLException e) {
            log.warn("[permission] 权限表缺少 chat_level 列：聊天页权限档位将按规则推导，无法记住显式选择。"
                    + "如需持久化档位，请执行：{}", CHAT_LEVEL_MIGRATION_HINT);
            return false;
        }
    }

    /** 覆盖已有记录；返回是否命中并更新了一行。 */
    private boolean update(
            Connection connection,
            String userKey,
            String sessionId,
            PermissionContextState state,
            String json,
            long now)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(PermissionSql.UPDATE)) {
            statement.setString(1, state.getMode().name());
            statement.setString(2, json);
            statement.setLong(3, now);
            statement.setString(4, userKey);
            statement.setString(5, sessionId);
            return statement.executeUpdate() == 1;
        }
    }

    /** 新增记录（并发下主键冲突时由数据库抛错，交由上层感知）。 */
    private void insert(
            Connection connection,
            String userKey,
            String sessionId,
            PermissionContextState state,
            String json,
            long now)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(PermissionSql.INSERT)) {
            statement.setString(1, userKey);
            statement.setString(2, sessionId);
            statement.setString(3, state.getMode().name());
            statement.setString(4, json);
            statement.setLong(5, now);
            statement.executeUpdate();
        }
    }

    /** 统一匿名用户的存储键：null / 空串 / __anon__ 归入同一命名空间（与 AgentScope 约定一致）。 */
    static String userKey(String userId) {
        if (userId == null || userId.isBlank() || "__anon__".equals(userId)) {
            return "__anon__";
        }
        return userId;
    }

    private static void validateSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
    }

    private static void rollbackQuietly(Connection connection, Throwable cause) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            cause.addSuppressed(rollbackError);
        }
    }

    private static void restoreAutoCommitQuietly(Connection connection, boolean autoCommit) {
        try {
            connection.setAutoCommit(autoCommit);
        } catch (SQLException ignored) {
            // 连接即将归还连接池，忽略恢复失败的异常。
        }
    }
}
