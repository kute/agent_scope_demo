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

/**
 * 基于 JDBC 的 {@link PermissionStateStore} 实现，支持 SQLite / MySQL / PostgreSQL / H2。
 *
 * <p>表 {@code agentscope_permission_state} 以 {@code (user_id, session_id)} 为主键，
 * {@code mode} 列保存权限模式便于运维查询，{@code permission_data} 列保存完整
 * {@link PermissionContextState} 的 JSON（模式 + 规则 + 工作目录）。
 *
 * <p>设计约定：
 * <ul>
 *   <li>SQL 全部集中在 {@link PermissionSql}，方法内不做字符串拼接，统一使用占位符绑定参数；</li>
 *   <li>建表由部署方执行 {@code db/schema-*.sql}，本类只在启动时校验表是否存在，缺失时快速失败并给出指引；</li>
 *   <li>写入采用“先 UPDATE，未命中再 INSERT”的通用写法（事务包裹），不依赖各数据库私有的 upsert 语法。</li>
 * </ul>
 */
public class JdbcPermissionStateStore implements PermissionStateStore {

    /** 初始化脚本的 classpath 路径说明，仅用于异常提示。 */
    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    /** 旧版结构（user_key 列）的迁移提示。 */
    private static final String LEGACY_SCHEMA_HINT =
            "检测到旧版权限表结构（列名为 user_key，当前代码使用 user_id）。"
                    + "请执行 starter/src/main/resources/db/migration-*-user-key-to-user-id.sql 完成迁移，"
                    + "或删除本地数据库后重新执行 db/schema-*.sql（见 README「数据库初始化」）";

    private final DataSource dataSource;

    public JdbcPermissionStateStore(DataSource dataSource) {
        this.dataSource = dataSource;
        verifyTable();
    }

    /** 启动时校验权限表已初始化，避免运行到一半才报“表不存在”。 */
    private void verifyTable() {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(PermissionSql.PROBE);
                ResultSet ignored = statement.executeQuery()) {
            // 能正常执行查询即代表表已存在。
        } catch (SQLException e) {
            if (isLegacySchema()) {
                throw new IllegalStateException(LEGACY_SCHEMA_HINT, e);
            }
            throw new IllegalStateException(
                    "权限状态表未初始化: " + PermissionSql.TABLE_NAME + "。" + SCHEMA_HINT, e);
        }
    }

    /** 探测是否为旧版表结构（存在 user_key 列），仅用于输出更准确的启动失败提示。 */
    private boolean isLegacySchema() {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(PermissionSql.LEGACY_PROBE);
                ResultSet ignored = statement.executeQuery()) {
            return true;
        } catch (SQLException ignored) {
            return false;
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
    public void close() {
        // DataSource 由 Spring 容器统一管理，这里无需关闭。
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
