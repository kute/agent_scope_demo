package org.example.persistence;

import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.util.JsonUtils;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;

/**
 * 基于 JDBC 的 {@link PermissionStateStore} 实现，支持 SQLite / MySQL / PostgreSQL / H2。
 *
 * <p>表 {@code agentscope_permission_state} 以 {@code (user_key, session_id)} 为主键，
 * {@code mode} 列保存权限模式便于直接查询，{@code permission_data} 列保存完整
 * {@link PermissionContextState} 的 JSON（模式 + 规则 + 工作目录）。
 *
 * <p>建表 DDL 与查询 SQL 使用标准 SQL；{@code permission_data} 的列类型与写入语句按数据库
 * 产品名选择：SQLite / PostgreSQL 使用 {@code TEXT + ON CONFLICT}，MySQL / MariaDB 使用
 * {@code LONGTEXT + ON DUPLICATE KEY UPDATE}，H2 使用 {@code CLOB + MERGE ... KEY}，
 * 其他数据库退回 {@code TEXT + UPDATE 未命中再 INSERT}。
 */
public class JdbcPermissionStateStore implements PermissionStateStore {

    /** 权限状态表名。 */
    public static final String TABLE_NAME = "agentscope_permission_state";

    private final DataSource dataSource;
    private final String selectSql;
    private final String upsertSql;
    private final String updateSql;
    private final String insertSql;
    private final String existsSql;
    private final String deleteSql;
    private final String listSessionsSql;

    public JdbcPermissionStateStore(DataSource dataSource) {
        this.dataSource = dataSource;
        this.selectSql = "SELECT permission_data FROM " + TABLE_NAME
                + " WHERE user_key = ? AND session_id = ?";
        this.updateSql = "UPDATE " + TABLE_NAME
                + " SET mode = ?, permission_data = ?, updated_at = ?"
                + " WHERE user_key = ? AND session_id = ?";
        this.insertSql = "INSERT INTO " + TABLE_NAME
                + " (user_key, session_id, mode, permission_data, updated_at)"
                + " VALUES (?, ?, ?, ?, ?)";
        this.existsSql = "SELECT 1 FROM " + TABLE_NAME
                + " WHERE user_key = ? AND session_id = ?";
        this.deleteSql = "DELETE FROM " + TABLE_NAME + " WHERE user_key = ? AND session_id = ?";
        this.listSessionsSql = "SELECT session_id FROM " + TABLE_NAME
                + " WHERE user_key = ? ORDER BY session_id";
        DatabaseKind kind = detectDatabaseKind(dataSource);
        this.upsertSql = upsertSql(kind);
        ensureTable(payloadType(kind));
    }

    private void ensureTable(String payloadType) {
        String ddl = "CREATE TABLE IF NOT EXISTS " + TABLE_NAME + " ("
                + " user_key VARCHAR(191) NOT NULL,"
                + " session_id VARCHAR(191) NOT NULL,"
                + " mode VARCHAR(32) NOT NULL,"
                + " permission_data " + payloadType + " NOT NULL,"
                + " updated_at BIGINT NOT NULL,"
                + " PRIMARY KEY (user_key, session_id)"
                + ")";
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.executeUpdate(ddl);
        } catch (SQLException e) {
            throw new IllegalStateException("初始化权限状态表失败: " + TABLE_NAME, e);
        }
    }

    /** 数据库产品类型：用于选择大文本列类型与写入语句。 */
    enum DatabaseKind {
        SQLITE,
        MYSQL,
        POSTGRESQL,
        H2,
        GENERIC
    }

    private static DatabaseKind detectDatabaseKind(DataSource dataSource) {
        String productName;
        try (Connection connection = dataSource.getConnection()) {
            productName = connection.getMetaData().getDatabaseProductName();
        } catch (SQLException e) {
            throw new IllegalStateException("无法从 DataSource 探测数据库类型", e);
        }
        String name = productName == null ? "" : productName.toLowerCase(Locale.ROOT);
        if (name.contains("sqlite")) {
            return DatabaseKind.SQLITE;
        }
        if (name.contains("mysql") || name.contains("mariadb")) {
            return DatabaseKind.MYSQL;
        }
        if (name.contains("postgresql")) {
            return DatabaseKind.POSTGRESQL;
        }
        if (name.contains("h2")) {
            return DatabaseKind.H2;
        }
        return DatabaseKind.GENERIC;
    }

    /** 按数据库类型选择大文本列类型，与 AgentScope JDBC 方言保持一致的思路。 */
    private static String payloadType(DatabaseKind kind) {
        if (kind == DatabaseKind.MYSQL) {
            return "LONGTEXT";
        }
        if (kind == DatabaseKind.H2) {
            return "CLOB";
        }
        return "TEXT";
    }

    /**
     * 单条原子 upsert 语句；未知数据库返回 null，改走通用的 UPDATE + INSERT 事务路径。
     * 参数顺序统一为 (user_key, session_id, mode, permission_data, updated_at)。
     */
    private static String upsertSql(DatabaseKind kind) {
        return switch (kind) {
            case SQLITE, POSTGRESQL -> "INSERT INTO " + TABLE_NAME
                    + " (user_key, session_id, mode, permission_data, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?)"
                    + " ON CONFLICT (user_key, session_id) DO UPDATE SET"
                    + " mode = excluded.mode,"
                    + " permission_data = excluded.permission_data,"
                    + " updated_at = excluded.updated_at";
            case MYSQL -> "INSERT INTO " + TABLE_NAME
                    + " (user_key, session_id, mode, permission_data, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE"
                    + " mode = VALUES(mode),"
                    + " permission_data = VALUES(permission_data),"
                    + " updated_at = VALUES(updated_at)";
            case H2 -> "MERGE INTO " + TABLE_NAME
                    + " (user_key, session_id, mode, permission_data, updated_at)"
                    + " KEY (user_key, session_id)"
                    + " VALUES (?, ?, ?, ?, ?)";
            case GENERIC -> null;
        };
    }

    @Override
    public Optional<PermissionContextState> find(String userId, String sessionId) {
        validateSession(sessionId);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(selectSql)) {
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
        String key = userKey(userId);
        long now = System.currentTimeMillis();
        if (upsertSql != null) {
            try (Connection connection = dataSource.getConnection();
                    PreparedStatement statement = connection.prepareStatement(upsertSql)) {
                statement.setString(1, key);
                statement.setString(2, sessionId);
                statement.setString(3, state.getMode().name());
                statement.setString(4, json);
                statement.setLong(5, now);
                statement.executeUpdate();
                return;
            } catch (SQLException e) {
                throw new IllegalStateException("保存权限状态失败, sessionId=" + sessionId, e);
            }
        }
        saveWithUpdateThenInsert(key, sessionId, state, json, now);
    }

    /** 未知数据库的通用写入：UPDATE 未命中再 INSERT，事务包裹。 */
    private void saveWithUpdateThenInsert(
            String key, String sessionId, PermissionContextState state, String json, long now) {
        try (Connection connection = dataSource.getConnection()) {
            boolean originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement update = connection.prepareStatement(updateSql)) {
                    update.setString(1, state.getMode().name());
                    update.setString(2, json);
                    update.setLong(3, now);
                    update.setString(4, key);
                    update.setString(5, sessionId);
                    if (update.executeUpdate() == 1) {
                        connection.commit();
                        return;
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(insertSql)) {
                    insert.setString(1, key);
                    insert.setString(2, sessionId);
                    insert.setString(3, state.getMode().name());
                    insert.setString(4, json);
                    insert.setLong(5, now);
                    insert.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                if (e instanceof SQLException sqlException) {
                    throw new IllegalStateException(
                            "保存权限状态失败, sessionId=" + sessionId, sqlException);
                }
                throw (RuntimeException) e;
            } finally {
                try {
                    connection.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {
                    // 忽略连接归还前的状态恢复失败。
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("保存权限状态失败, sessionId=" + sessionId, e);
        }
    }

    @Override
    public boolean exists(String userId, String sessionId) {
        validateSession(sessionId);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(existsSql)) {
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
                PreparedStatement statement = connection.prepareStatement(deleteSql)) {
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
                PreparedStatement statement = connection.prepareStatement(listSessionsSql)) {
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
}
