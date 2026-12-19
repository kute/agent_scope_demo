package org.example.scaffold.model.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import java.nio.file.Path;
import java.util.List;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.model.config.ModelConfig;
import org.example.scaffold.model.persistence.JdbcModelConfigStore;
import org.example.scaffold.model.persistence.StoredModelConfig;
import org.example.scaffold.model.provider.DashScopeModelStrategy;
import org.example.scaffold.model.provider.ModelProvider;
import org.example.scaffold.model.provider.OpenAiModelStrategy;
import org.example.scaffold.model.runtime.ReloadableModel;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.properties.ModelProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class ModelConfigServiceTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";

    @TempDir
    Path tempDir;

    private SQLiteDataSource dataSource(String fileName) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve(fileName).toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        return dataSource;
    }

    private SensitiveTextCipher cipher() {
        return new SensitiveTextCipher(PASSWORD, SALT);
    }

    private ModelProvider modelProvider() {
        return new ModelProvider(List.of(new DashScopeModelStrategy(), new OpenAiModelStrategy()));
    }

    private JdbcModelConfigStore newStore(SQLiteDataSource dataSource) {
        return new JdbcModelConfigStore(
                new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource));
    }

    private ModelProperties properties(
            String provider, String modelName, String baseUrl, String apiKey, boolean stream) {
        ModelProperties properties = new ModelProperties();
        properties.setProvider(provider);
        properties.setModelName(modelName);
        properties.setBaseUrl(baseUrl);
        properties.setApiKey(apiKey);
        properties.setStream(stream);
        return properties;
    }

    private StoredModelConfig row(
            String provider,
            String modelName,
            String baseUrl,
            String apiKeyEncrypted,
            Boolean stream,
            boolean enabled) {
        return new StoredModelConfig(
                provider, modelName, baseUrl, apiKeyEncrypted, stream, enabled, 1000L, "tester");
    }

    @Test
    void recordToStringShouldNotExposeApiKey() {
        ModelConfigInput input = new ModelConfigInput(
                "openai", "gpt-4.1-mini", "https://api.openai.com/v1",
                "sk-should-not-appear-123456", false, true, true, "admin");
        assertFalse(input.toString().contains("sk-should-not-appear-123456"));
        assertTrue(input.toString().contains("****"));

        StoredModelConfig stored = row(
                "openai", "gpt-4.1-mini", "https://api.openai.com/v1",
                "ENC1:cipher-should-not-appear", true, true);
        assertFalse(stored.toString().contains("ENC1:cipher-should-not-appear"));
        assertTrue(stored.toString().contains("****"));
    }

    @Test
    void dbConfigShouldOverridePropertiesWithFieldLevelInheritance() {
        SQLiteDataSource dataSource = dataSource("db-override.db");
        JdbcModelConfigStore store = newStore(dataSource);
        SensitiveTextCipher cipher = cipher();
        String dbKey = "sk-db-key-987654321";
        store.saveDefault(row(
                "",
                "qwen-max",
                null,
                cipher.encrypt(dbKey),
                null,
                true));

        ModelProperties fallback = properties(
                "dashscope",
                "qwen-fallback",
                "https://dashscope.aliyuncs.com/compatible-mode/v1",
                "sk-fallback-key-123456",
                true);
        ReloadableModel reloadableModel = new ReloadableModel();
        ModelConfigService service = new ModelConfigService(
                fallback, store, cipher, modelProvider(), reloadableModel);

        assertTrue(service.hasActiveModel());
        ModelConfig config = service.currentConfig().orElseThrow();
        assertEquals(ModelConfig.Source.DATABASE, config.source());
        assertEquals("dashscope", config.provider());
        assertEquals("qwen-max", config.modelName());
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1", config.baseUrl());
        assertEquals(dbKey, config.apiKey());
        assertTrue(config.stream());
        assertFalse(config.toString().contains(dbKey), "toString 不应暴露明文 API Key");
        assertEquals("qwen-max", reloadableModel.getModelName());
        assertInstanceOf(
                DashScopeChatModel.class,
                reloadableModel.active().orElseThrow().model());
    }

    @Test
    void openAiDbConfigShouldInheritKeyAndStreamWhenBlank() {
        SQLiteDataSource dataSource = dataSource("openai-inherit.db");
        JdbcModelConfigStore store = newStore(dataSource);
        SensitiveTextCipher cipher = cipher();
        // 仅显式配置 provider / model_name / base_url，API Key 与 stream 继承 demo.model.*
        store.saveDefault(row(
                "openai",
                "gpt-4.1-mini",
                "https://api.openai.com/v1",
                null,
                null,
                true));

        ModelProperties fallback = properties(
                "dashscope", "qwen-fallback", "", "sk-env-fallback-key-123", false);
        ReloadableModel reloadableModel = new ReloadableModel();
        ModelConfigService service = new ModelConfigService(
                fallback, store, cipher, modelProvider(), reloadableModel);

        ModelConfig config = service.currentConfig().orElseThrow();
        assertEquals(ModelConfig.Source.DATABASE, config.source());
        assertEquals("openai", config.provider());
        assertEquals("gpt-4.1-mini", config.modelName());
        assertEquals("https://api.openai.com/v1", config.baseUrl());
        assertEquals("sk-env-fallback-key-123", config.apiKey());
        assertFalse(config.stream());
        assertInstanceOf(OpenAIChatModel.class, reloadableModel.active().orElseThrow().model());
    }

    @Test
    void noOrDisabledDbRowShouldFallbackToSpringProperties() {
        SQLiteDataSource dataSource = dataSource("fallback.db");
        JdbcModelConfigStore store = newStore(dataSource);
        SensitiveTextCipher cipher = cipher();
        ModelProperties fallback = properties(
                "openai",
                "gpt-4.1-mini",
                "https://api.openai.com/v1",
                "sk-fallback-key-123456",
                true);

        ReloadableModel reloadableModel = new ReloadableModel();
        ModelConfigService service = new ModelConfigService(
                fallback, store, cipher, modelProvider(), reloadableModel);
        ModelConfig config = service.currentConfig().orElseThrow();
        assertEquals(ModelConfig.Source.PROPERTIES, config.source());
        assertEquals("openai", config.provider());
        assertEquals("gpt-4.1-mini", config.modelName());
        assertEquals("sk-fallback-key-123456", config.apiKey());
        assertInstanceOf(OpenAIChatModel.class, reloadableModel.active().orElseThrow().model());

        // 停用的数据库记录不参与解析，继续整体回退 demo.model.*
        store.saveDefault(row(
                "dashscope",
                "disabled-model",
                "",
                cipher.encrypt("sk-disabled-key-123456"),
                false,
                false));
        service.refresh();
        ModelConfig refreshed = service.currentConfig().orElseThrow();
        assertEquals(ModelConfig.Source.PROPERTIES, refreshed.source());
        assertEquals("gpt-4.1-mini", refreshed.modelName());
    }

    @Test
    void noConfigShouldStayOfflineAndReloadableModelShouldFailWithGuide() {
        SQLiteDataSource dataSource = dataSource("offline.db");
        JdbcModelConfigStore store = newStore(dataSource);
        ModelProperties fallback = properties("dashscope", "qwen-plus", "", "", true);
        ReloadableModel reloadableModel = new ReloadableModel();
        ModelConfigService service = new ModelConfigService(
                fallback, store, cipher(), modelProvider(), reloadableModel);

        assertFalse(service.hasActiveModel());
        assertTrue(service.currentConfig().isEmpty());
        assertEquals("unconfigured", reloadableModel.getModelName());
        assertEquals(0, reloadableModel.getContextWindowSize());
        assertFalse(reloadableModel.supportsNativeStructuredOutput());

        IllegalStateException error = assertThrows(
                IllegalStateException.class,
                () -> reloadableModel.stream(List.of(), List.of(), null));
        assertTrue(error.getMessage().contains("模型尚未配置"));
        assertTrue(error.getMessage().contains("demo.model.api-key"));
    }

    @Test
    void refreshShouldHotSwapModelAndKeepOldOneOnFailure() {
        SQLiteDataSource dataSource = dataSource("refresh.db");
        JdbcModelConfigStore store = newStore(dataSource);
        SensitiveTextCipher cipher = cipher();
        ModelProperties fallback = properties(
                "openai",
                "gpt-fallback",
                "https://api.openai.com/v1",
                "sk-fallback-key-123456",
                true);
        ReloadableModel reloadableModel = new ReloadableModel();
        ModelConfigService service = new ModelConfigService(
                fallback, store, cipher, modelProvider(), reloadableModel);
        assertEquals("gpt-fallback", reloadableModel.getModelName());

        // 外部修改数据库后，未调用 refresh 前仍使用旧模型
        store.saveDefault(row(
                "openai",
                "gpt-from-db",
                "https://api.openai.com/v1",
                cipher.encrypt("sk-db-key-123456789"),
                false,
                true));
        assertEquals("gpt-fallback", reloadableModel.getModelName());

        service.refresh();
        assertEquals("gpt-from-db", reloadableModel.getModelName());
        assertEquals(ModelConfig.Source.DATABASE, service.currentConfig().orElseThrow().source());

        // 写入非法配置（baseUrl 使用非法协议，且显式值不会继承兜底 baseUrl）后刷新失败，应保留当前生效模型
        store.saveDefault(row(
                "openai",
                "gpt-invalid",
                "ftp://invalid.example.com/v1",
                cipher.encrypt("sk-bad-key-123456789"),
                null,
                true));
        assertThatThrownBy(service::refresh)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http");
        assertEquals("gpt-from-db", reloadableModel.getModelName());
        assertEquals("gpt-from-db", service.currentConfig().orElseThrow().modelName());

        // 删除数据库配置后刷新回退到 demo.model.*
        store.deleteDefault();
        service.refresh();
        assertEquals("gpt-fallback", reloadableModel.getModelName());
        assertEquals(ModelConfig.Source.PROPERTIES, service.currentConfig().orElseThrow().source());
    }

    @Test
    void saveConfigShouldEncryptPersistPreserveAndClearApiKey() {
        SQLiteDataSource dataSource = dataSource("save.db");
        JdbcModelConfigStore store = newStore(dataSource);
        SensitiveTextCipher cipher = cipher();
        ModelProperties fallback = properties(
                "dashscope",
                "qwen-plus",
                "",
                "sk-env-fallback-key-123",
                true);
        ReloadableModel reloadableModel = new ReloadableModel();
        ModelConfigService service = new ModelConfigService(
                fallback, store, cipher, modelProvider(), reloadableModel);
        assertEquals(ModelConfig.Source.PROPERTIES, service.currentConfig().orElseThrow().source());

        String plainKey = "sk-new-secret-key-123456";
        ModelConfig saved = service.saveConfig(new ModelConfigInput(
                        "openai",
                        "gpt-4.1-mini",
                        "https://api.openai.com/v1",
                        plainKey,
                        false,
                        false,
                        true,
                        "admin"))
                .orElseThrow();
        assertEquals(ModelConfig.Source.DATABASE, saved.source());
        assertEquals("openai", saved.provider());
        assertEquals("gpt-4.1-mini", saved.modelName());
        assertEquals("https://api.openai.com/v1", saved.baseUrl());
        assertEquals(plainKey, saved.apiKey());
        assertFalse(saved.stream());
        assertEquals("gpt-4.1-mini", reloadableModel.getModelName());
        assertInstanceOf(OpenAIChatModel.class, reloadableModel.active().orElseThrow().model());

        StoredModelConfig stored = store.findDefault().orElseThrow();
        assertNotNull(stored.apiKeyEncrypted());
        assertThat(stored.apiKeyEncrypted()).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(stored.apiKeyEncrypted()).doesNotContain(plainKey);
        assertEquals("admin", stored.updatedBy());
        assertTrue(stored.enabled());
        assertEquals(Boolean.FALSE, stored.stream());
        String firstCipher = stored.apiKeyEncrypted();

        // API Key 留空且不清理：保留数据库已有密文
        service.saveConfig(new ModelConfigInput(
                "openai",
                "gpt-4.1-mini",
                "https://api.openai.com/v1",
                "  ",
                false,
                false,
                true,
                "admin"));
        assertEquals(firstCipher, store.findDefault().orElseThrow().apiKeyEncrypted());
        assertEquals(plainKey, service.currentConfig().orElseThrow().apiKey());

        // clearApiKey=true：清除密文，改为继承 demo.model.api-key
        service.saveConfig(new ModelConfigInput(
                "openai",
                "gpt-4.1-mini",
                "https://api.openai.com/v1",
                null,
                true,
                false,
                true,
                "admin"));
        StoredModelConfig cleared = store.findDefault().orElseThrow();
        assertNull(cleared.apiKeyEncrypted());
        assertEquals("sk-env-fallback-key-123", service.currentConfig().orElseThrow().apiKey());
        assertEquals(ModelConfig.Source.DATABASE, service.currentConfig().orElseThrow().source());

        // clearConfig：删除数据库配置，整体回退 demo.model.*
        ModelConfig fallbackAgain = service.clearConfig().orElseThrow();
        assertTrue(store.findDefault().isEmpty());
        assertEquals(ModelConfig.Source.PROPERTIES, fallbackAgain.source());
        assertEquals("qwen-plus", fallbackAgain.modelName());
        assertEquals("qwen-plus", reloadableModel.getModelName());
    }

    @Test
    void saveConfigAndStartupShouldRejectInvalidConfigOrMissingCrypto() {
        SQLiteDataSource dataSource = dataSource("invalid.db");
        JdbcModelConfigStore store = newStore(dataSource);
        SensitiveTextCipher cipher = cipher();
        ModelProperties fallback = properties("dashscope", "qwen-plus", "", "sk-env-key-123456", true);

        ModelConfigService service = new ModelConfigService(
                fallback, store, cipher, modelProvider(), new ReloadableModel());

        // 非法 provider
        assertThatThrownBy(() -> service.saveConfig(new ModelConfigInput(
                        "unknown", "m", "", "sk-key-123456", false, true, true, "admin")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持的模型提供方");
        assertTrue(store.findDefault().isEmpty());

        // openai 缺少 base-url（fallback 的 base-url 也为空）
        assertThatThrownBy(() -> service.saveConfig(new ModelConfigInput(
                        "openai", "gpt-4.1-mini", "", "sk-key-123456", false, true, true, "admin")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("base-url");
        assertTrue(store.findDefault().isEmpty());

        // 非法 base-url 协议
        assertThatThrownBy(() -> service.saveConfig(new ModelConfigInput(
                        "openai",
                        "gpt-4.1-mini",
                        "ftp://example.com/v1",
                        "sk-key-123456",
                        false,
                        true,
                        true,
                        "admin")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http");
        assertTrue(store.findDefault().isEmpty());

        // 未配置加密密钥时不允许写入 API Key
        SensitiveTextCipher unconfiguredCipher = new SensitiveTextCipher("", "");
        ModelConfigService noCryptoService = new ModelConfigService(
                properties("dashscope", "qwen-plus", "", "", true),
                store,
                unconfiguredCipher,
                modelProvider(),
                new ReloadableModel());
        assertThatThrownBy(() -> noCryptoService.saveConfig(new ModelConfigInput(
                        "dashscope", "qwen-plus", "", "sk-key-123456", false, true, true, "admin")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AGENTSCOPE_MODEL_CRYPTO_PASSWORD");
        assertTrue(store.findDefault().isEmpty());

        // 启动时库内配置非法应快速失败
        store.saveDefault(row(
                "unknown", "bad-model", "", cipher.encrypt("sk-key-123456"), null, true));
        assertThatThrownBy(() -> new ModelConfigService(
                        fallback, store, cipher, modelProvider(), new ReloadableModel()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持的模型提供方");

        // 启动时库内存在明文 Key 应快速失败（不支持历史明文）
        store.saveDefault(row(
                "dashscope", "qwen-plus", "", "sk-plaintext-key", null, true));
        assertThatThrownBy(() -> new ModelConfigService(
                        fallback, store, cipher, modelProvider(), new ReloadableModel()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ENC1:");
    }
}
