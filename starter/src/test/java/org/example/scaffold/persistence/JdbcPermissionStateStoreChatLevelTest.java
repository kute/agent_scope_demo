package org.example.scaffold.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Optional;
import org.example.scaffold.permission.ChatPermissionLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

/**
 * 权限档位列（{@code chat_level}）的读写与「旧库缺列」降级测试。
 */
class JdbcPermissionStateStoreChatLevelTest {

    private static final String USER_ID = "u-1";
    private static final String SESSION_ID = "s-1";

    @TempDir
    Path tempDir;

    private SQLiteDataSource dataSource(String name) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve(name).toAbsolutePath());
        return dataSource;
    }

    @Test
    void shouldPersistAndReadChatLevel() {
        SQLiteDataSource dataSource = dataSource("with-level.db");
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        JdbcPermissionStateStore store = new JdbcPermissionStateStore(dataSource);

        store.save(USER_ID, SESSION_ID, PermissionContextState.builder()
                .mode(PermissionMode.BYPASS)
                .build());
        assertTrue(store.findChatLevel(USER_ID, SESSION_ID).isEmpty(), "未选择档位时返回空");

        store.saveChatLevel(USER_ID, SESSION_ID, ChatPermissionLevel.AUTO);
        assertEquals(ChatPermissionLevel.AUTO, store.findChatLevel(USER_ID, SESSION_ID).orElseThrow());

        // 保存权限规则不应覆盖已选档位。
        store.save(USER_ID, SESSION_ID, PermissionContextState.builder()
                .mode(PermissionMode.DEFAULT)
                .build());
        assertEquals(ChatPermissionLevel.AUTO, store.findChatLevel(USER_ID, SESSION_ID).orElseThrow());
    }

    @Test
    void shouldDegradeWhenChatLevelColumnMissing() throws Exception {
        SQLiteDataSource dataSource = dataSource("legacy.db");
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            // 模拟未迁移的旧库：权限表没有 chat_level 列。
            statement.execute("""
                    CREATE TABLE agentscope_permission_state (
                      user_id         VARCHAR(191) NOT NULL,
                      session_id      VARCHAR(191) NOT NULL,
                      mode            VARCHAR(32)  NOT NULL,
                      permission_data TEXT         NOT NULL,
                      updated_at      BIGINT       NOT NULL,
                      PRIMARY KEY (user_id, session_id)
                    )
                    """);
        }

        JdbcPermissionStateStore store = new JdbcPermissionStateStore(dataSource);

        // 权限规则本身照常可用。
        store.save(USER_ID, SESSION_ID, PermissionContextState.builder()
                .mode(PermissionMode.DEFAULT)
                .build());
        Optional<PermissionContextState> state = store.find(USER_ID, SESSION_ID);
        assertTrue(state.isPresent());
        assertEquals(PermissionMode.DEFAULT, state.get().getMode());

        // 档位读写降级为空操作，不抛异常。
        store.saveChatLevel(USER_ID, SESSION_ID, ChatPermissionLevel.FULL);
        assertFalse(store.findChatLevel(USER_ID, SESSION_ID).isPresent());
    }
}
