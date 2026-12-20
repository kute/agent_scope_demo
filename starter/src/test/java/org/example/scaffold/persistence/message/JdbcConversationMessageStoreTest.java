package org.example.scaffold.persistence.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 会话消息存储测试（SQLite 临时库）：正文加解密回环、密文落库与游标分页。
 */
class JdbcConversationMessageStoreTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long T0 = 1_700_000_000_000L;

    @TempDir
    Path tempDir;

    private JdbcTemplate jdbcTemplate;
    private SensitiveTextCipher cipher;
    private JdbcConversationMessageStore store;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("message-store.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        jdbcTemplate = new JdbcTemplate(dataSource);
        cipher = new SensitiveTextCipher(PASSWORD, SALT);
        store = new JdbcConversationMessageStore(jdbcTemplate, cipher);
    }

    private static ConversationMessage message(
            String id, String sessionId, String role, String content, long createdAt) {
        return new ConversationMessage(
                id,
                sessionId,
                "run-" + id,
                "u-1",
                role,
                content,
                "text",
                "{\"model\":\"qwen\"}",
                createdAt);
    }

    @Test
    void saveShouldStoreCipherTextOnlyAndFindByIdShouldDecrypt() {
        String plain = "这是用户的私密问题：帮我分析合同条款";
        ConversationMessage original = message("msg-1", "s-1", "user", plain, T0);

        store.save(original);

        // 数据库仅保存 ENC1 密文，不出现明文
        String encrypted = jdbcTemplate.queryForObject(
                "SELECT content_encrypted FROM conversation_message WHERE message_id = ?",
                String.class,
                "msg-1");
        assertThat(encrypted).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(encrypted).doesNotContain(plain);
        // 内存模型 toString 不输出正文
        assertThat(original.toString()).doesNotContain(plain);

        ConversationMessage loaded = store.findById("msg-1").orElseThrow();
        assertEquals("msg-1", loaded.messageId());
        assertEquals("s-1", loaded.sessionId());
        assertEquals("run-msg-1", loaded.runId());
        assertEquals("u-1", loaded.userId());
        assertEquals("USER", loaded.role());
        assertEquals(plain, loaded.content());
        assertEquals("text", loaded.contentType());
        assertEquals("{\"model\":\"qwen\"}", loaded.metadataJson());
        assertEquals(T0, loaded.createdAt());

        assertThat(store.findById("missing")).isEmpty();
        assertThat(store.findById("")).isEmpty();
    }

    @Test
    void listBySessionShouldPaginateDescendingByCreatedAtThenMessageId() {
        // 同一时间戳两条消息，验证 message_id 倒序破除歧义
        store.save(message("m-a", "s-1", "user", "A", T0 + 1000));
        store.save(message("m-b", "s-1", "assistant", "B", T0 + 1000));
        store.save(message("m-c", "s-1", "user", "C", T0 + 2000));
        store.save(message("m-d", "s-1", "assistant", "D", T0 + 3000));
        store.save(message("m-e", "s-1", "user", "E", T0 + 4000));
        // 其他会话消息不混入
        store.save(message("m-other", "s-2", "user", "other", T0 + 5000));

        List<ConversationMessage> page1 = store.listBySession("s-1", null, null, 2);
        assertThat(page1).extracting(ConversationMessage::messageId)
                .containsExactly("m-e", "m-d");

        ConversationMessage cursor1 = page1.get(page1.size() - 1);
        List<ConversationMessage> page2 = store.listBySession(
                "s-1", cursor1.createdAt(), cursor1.messageId(), 2);
        assertThat(page2).extracting(ConversationMessage::messageId)
                .containsExactly("m-c", "m-b");

        ConversationMessage cursor2 = page2.get(page2.size() - 1);
        List<ConversationMessage> page3 = store.listBySession(
                "s-1", cursor2.createdAt(), cursor2.messageId(), 2);
        assertThat(page3).extracting(ConversationMessage::messageId)
                .containsExactly("m-a");

        ConversationMessage cursor3 = page3.get(page3.size() - 1);
        assertThat(store.listBySession(
                        "s-1", cursor3.createdAt(), cursor3.messageId(), 2))
                .isEmpty();

        // 解密后的正文完整
        List<String> contents = new ArrayList<>();
        store.listBySession("s-1", null, null, 100)
                .forEach(item -> contents.add(item.content()));
        assertThat(contents).containsExactly("E", "D", "C", "B", "A");
    }

    @Test
    void invalidCursorOrLimitShouldBeRejected() {
        assertThatThrownBy(() -> store.listBySession("s-1", null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.listBySession("s-1", null, null, 1001))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.listBySession(" ", null, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.listBySession("s-1", T0, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.listBySession("s-1", null, "m-1", 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.save(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unconfiguredCipherShouldFailOnSaveWithKeyHint() {
        JdbcConversationMessageStore unconfigured =
                new JdbcConversationMessageStore(jdbcTemplate, new SensitiveTextCipher("", ""));

        assertThatThrownBy(() -> unconfigured.save(message("m-1", "s-1", "user", "secret", T0)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AGENTSCOPE_MODEL_CRYPTO_PASSWORD");
    }
}
