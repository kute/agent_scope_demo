package org.example.scaffold.model.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.model.Model;
import java.nio.file.Path;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.model.persistence.JdbcModelConfigStore;
import org.example.scaffold.model.persistence.StoredModelConfig;
import org.example.scaffold.model.provider.DashScopeModelStrategy;
import org.example.scaffold.model.provider.OpenAiModelStrategy;
import org.example.scaffold.model.runtime.ReloadableModel;
import org.example.scaffold.model.service.ModelConfigService;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class ModelConfigurationTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final Class<?>[] MODEL_CONFIGURATION = {
            ModelConfiguration.class, DashScopeModelStrategy.class, OpenAiModelStrategy.class
    };

    @TempDir
    Path tempDir;

    private void initSchemaAndRow(Path databaseFile) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + databaseFile.toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");

        String encryptedKey = new SensitiveTextCipher(PASSWORD, SALT).encrypt("sk-db-key-123456789");
        new JdbcModelConfigStore(
                        new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource))
                .saveDefault(new StoredModelConfig(
                        "openai",
                        "db-model-from-table",
                        "https://api.openai.com/v1",
                        encryptedKey,
                        true,
                        true,
                        1000L,
                        "tester"));
    }

    private static AutoConfigurations jdbcAutoConfigurations() {
        return AutoConfigurations.of(
                DataSourceAutoConfiguration.class,
                JdbcTemplateAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class);
    }

    @Test
    void springShouldLoadDbModelConfigAtStartupAndExposeReloadableModel() {
        Path databaseFile = tempDir.resolve("wired.db");
        initSchemaAndRow(databaseFile);

        new ApplicationContextRunner()
                .withConfiguration(jdbcAutoConfigurations())
                .withUserConfiguration(MODEL_CONFIGURATION)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + databaseFile.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC",
                        "demo.model.provider=dashscope",
                        "demo.model.model-name=fallback-model",
                        "demo.model.api-key=sk-fallback-key",
                        "demo.model.stream=true",
                        "agentscope.model.crypto.password=" + PASSWORD,
                        "agentscope.model.crypto.salt=" + SALT)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ModelConfigService service = context.getBean(ModelConfigService.class);
                    assertTrue(service.hasActiveModel());
                    ModelConfig config = service.currentConfig().orElseThrow();
                    assertEquals(ModelConfig.Source.DATABASE, config.source());
                    assertEquals("openai", config.provider());
                    assertEquals("db-model-from-table", config.modelName());
                    assertEquals("sk-db-key-123456789", config.apiKey());

                    ReloadableModel reloadable = context.getBean(ReloadableModel.class);
                    assertEquals("db-model-from-table", reloadable.getModelName());
                    assertSame(reloadable, context.getBean(Model.class));
                });
    }

    @Test
    void springShouldStartOfflineWhenNoDbRowAndNoPropertiesKey() {
        Path databaseFile = tempDir.resolve("offline-wired.db");
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + databaseFile.toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");

        new ApplicationContextRunner()
                .withConfiguration(jdbcAutoConfigurations())
                .withUserConfiguration(MODEL_CONFIGURATION)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + databaseFile.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC",
                        "demo.model.provider=dashscope",
                        "demo.model.model-name=qwen-plus",
                        "demo.model.api-key=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ModelConfigService service = context.getBean(ModelConfigService.class);
                    assertFalse(service.hasActiveModel());
                    assertEquals("unconfigured", context.getBean(ReloadableModel.class).getModelName());
                });
    }

    @Test
    void missingModelConfigTableShouldFailFastWithSchemaHint() {
        Path databaseFile = tempDir.resolve("missing-model-table.db");
        new ApplicationContextRunner()
                .withConfiguration(jdbcAutoConfigurations())
                .withUserConfiguration(MODEL_CONFIGURATION)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + databaseFile.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("agentscope_model_config")
                            .hasStackTraceContaining("schema-*.sql");
                });
    }
}
