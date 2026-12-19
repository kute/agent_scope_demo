package org.example.scaffold.model.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteDataSource;

class JdbcModelConfigStoreTest {

    @TempDir
    Path tempDir;

    private JdbcModelConfigStore store(SQLiteDataSource dataSource) {
        return new JdbcModelConfigStore(
                new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource));
    }

    private SQLiteDataSource dataSource(Path file) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + file.toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        return dataSource;
    }

    @Test
    void missingTableShouldFailFastWithInitializationHint() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("missing.db").toAbsolutePath());

        IllegalStateException error =
                assertThrows(IllegalStateException.class, () -> store(dataSource));
        assertTrue(error.getMessage().contains(ModelConfigSql.TABLE_NAME));
        assertTrue(error.getMessage().contains("schema-*.sql"));
    }

    @Test
    void defaultConfigShouldInsertReadUpdateAndDelete() {
        JdbcModelConfigStore store =
                store(dataSource(tempDir.resolve("model-config.db")));
        assertTrue(store.findDefault().isEmpty());

        StoredModelConfig first = new StoredModelConfig(
                "openai",
                "gpt-4.1-mini",
                "https://api.openai.com/v1",
                "ENC1:first-cipher",
                false,
                true,
                1000L,
                "tester");
        store.saveDefault(first);

        StoredModelConfig loaded = store.findDefault().orElseThrow();
        assertEquals("openai", loaded.provider());
        assertEquals("gpt-4.1-mini", loaded.modelName());
        assertEquals("https://api.openai.com/v1", loaded.baseUrl());
        assertEquals("ENC1:first-cipher", loaded.apiKeyEncrypted());
        assertEquals(Boolean.FALSE, loaded.stream());
        assertTrue(loaded.enabled());
        assertEquals(1000L, loaded.updatedAt());
        assertEquals("tester", loaded.updatedBy());

        // 更新同一条默认记录（含 nullable 字段）
        StoredModelConfig second = new StoredModelConfig(
                "dashscope", "", null, null, null, false, 2000L, "admin");
        store.saveDefault(second);
        StoredModelConfig updated = store.findDefault().orElseThrow();
        assertEquals("dashscope", updated.provider());
        assertEquals("", updated.modelName());
        assertNull(updated.baseUrl());
        assertNull(updated.apiKeyEncrypted());
        assertNull(updated.stream());
        assertFalse(updated.enabled());
        assertEquals(2000L, updated.updatedAt());
        assertEquals("admin", updated.updatedBy());

        store.deleteDefault();
        assertTrue(store.findDefault().isEmpty());
    }
}
