package org.example.scaffold.controller.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.util.List;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.model.persistence.JdbcModelConfigStore;
import org.example.scaffold.model.persistence.StoredModelConfig;
import org.example.scaffold.model.provider.DashScopeModelStrategy;
import org.example.scaffold.model.provider.ModelProvider;
import org.example.scaffold.model.provider.OpenAiModelStrategy;
import org.example.scaffold.model.runtime.ReloadableModel;
import org.example.scaffold.model.service.ModelConfigService;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.properties.ModelProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelConfigControllerTest {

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

    private ModelProvider modelProvider() {
        return new ModelProvider(List.of(new DashScopeModelStrategy(), new OpenAiModelStrategy()));
    }

    private ModelConfigService service(SQLiteDataSource dataSource) {
        JdbcModelConfigStore store = new JdbcModelConfigStore(
                new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource));
        return new ModelConfigService(
                properties(),
                store,
                new SensitiveTextCipher(PASSWORD, SALT),
                modelProvider(),
                new ReloadableModel());
    }

    private ModelProperties properties() {
        ModelProperties properties = new ModelProperties();
        properties.setProvider("dashscope");
        properties.setModelName("qwen-fallback");
        properties.setApiKey("sk-fallback-key-123456");
        properties.setStream(true);
        return properties;
    }

    @Test
    void httpEndpointsShouldQueryUpdateRefreshAndClearModelConfig() throws Exception {
        SQLiteDataSource dataSource = dataSource("controller.db");
        ModelConfigService service = service(dataSource);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ModelConfigController(service)).build();

        // 初始无数据库配置：使用兜底配置
        mockMvc.perform(get("/api/model/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.source").value("PROPERTIES"))
                .andExpect(jsonPath("$.provider").value("dashscope"))
                .andExpect(jsonPath("$.modelName").value("qwen-fallback"))
                .andExpect(jsonPath("$.maskedApiKey").value("sk-f****3456"))
                .andExpect(jsonPath("$.apiKey").doesNotExist());

        // PUT 保存数据库配置：返回脱敏结果，落库内容为 ENC1 密文
        String plainKey = "sk-http-secret-123456";
        String requestBody = """
                {
                  "provider": "openai",
                  "modelName": "gpt-4.1-mini",
                  "baseUrl": "https://api.openai.com/v1",
                  "apiKey": "%s",
                  "stream": false,
                  "enabled": true,
                  "updatedBy": "api-test"
                }
                """.formatted(plainKey);
        MvcResult updated = mockMvc.perform(put("/api/model/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.source").value("DATABASE"))
                .andExpect(jsonPath("$.provider").value("openai"))
                .andExpect(jsonPath("$.modelName").value("gpt-4.1-mini"))
                .andExpect(jsonPath("$.baseUrl").value("https://api.openai.com/v1"))
                .andExpect(jsonPath("$.stream").value(false))
                .andExpect(jsonPath("$.maskedApiKey").value("sk-h****3456"))
                .andReturn();
        assertThat(updated.getResponse().getContentAsString()).doesNotContain(plainKey);

        StoredModelConfig stored = new JdbcModelConfigStore(
                        new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource))
                .findDefault()
                .orElseThrow();
        assertThat(stored.apiKeyEncrypted()).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(stored.apiKeyEncrypted()).doesNotContain(plainKey);

        // GET 与 POST /refresh 均返回数据库配置的脱敏信息
        mockMvc.perform(get("/api/model/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("DATABASE"))
                .andExpect(jsonPath("$.modelName").value("gpt-4.1-mini"));
        mockMvc.perform(post("/api/model/config/refresh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.source").value("DATABASE"));

        // 非法参数返回 400，且不改变当前配置
        mockMvc.perform(put("/api/model/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"unknown\",\"modelName\":\"bad\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        // DELETE 清除数据库配置，回退到 demo.model.*
        mockMvc.perform(delete("/api/model/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.source").value("PROPERTIES"))
                .andExpect(jsonPath("$.provider").value("dashscope"))
                .andExpect(jsonPath("$.modelName").value("qwen-fallback"));
    }

    @Test
    void offlineStateShouldBeExposedAsInactiveResponse() throws Exception {
        SQLiteDataSource dataSource = dataSource("offline-controller.db");
        ModelProperties fallback = properties();
        fallback.setApiKey("");
        ModelConfigService service = new ModelConfigService(
                fallback,
                new JdbcModelConfigStore(
                        new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource)),
                new SensitiveTextCipher(PASSWORD, SALT),
                modelProvider(),
                new ReloadableModel());
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ModelConfigController(service)).build();

        mockMvc.perform(get("/api/model/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.source").value("NONE"))
                .andExpect(jsonPath("$.maskedApiKey").value(""));
    }
}
