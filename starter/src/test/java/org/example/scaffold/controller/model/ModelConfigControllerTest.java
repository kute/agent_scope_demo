package org.example.scaffold.controller.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.controller.advice.GlobalExceptionHandler;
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
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * WebFlux 下模型配置接口回归：原 MockMvc 断言全部保留，仅迁移到 WebTestClient。
 */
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

    private WebTestClient webTestClient(ModelConfigService service) {
        return WebTestClient.bindToController(new ModelConfigController(service))
                .controllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void httpEndpointsShouldQueryUpdateRefreshAndClearModelConfig() {
        SQLiteDataSource dataSource = dataSource("controller.db");
        ModelConfigService service = service(dataSource);
        WebTestClient client = webTestClient(service);

        // 初始无数据库配置：使用兜底配置
        client.get().uri("/api/model/config")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.active").isEqualTo(true)
                .jsonPath("$.source").isEqualTo("PROPERTIES")
                .jsonPath("$.provider").isEqualTo("dashscope")
                .jsonPath("$.modelName").isEqualTo("qwen-fallback")
                .jsonPath("$.maskedApiKey").isEqualTo("sk-f****3456")
                .jsonPath("$.apiKey").doesNotExist()
                .jsonPath("$.apiKeyEncrypted").doesNotExist();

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
        EntityExchangeResult<byte[]> updated = client.put().uri("/api/model/config")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestBody)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.active").isEqualTo(true)
                .jsonPath("$.source").isEqualTo("DATABASE")
                .jsonPath("$.provider").isEqualTo("openai")
                .jsonPath("$.modelName").isEqualTo("gpt-4.1-mini")
                .jsonPath("$.baseUrl").isEqualTo("https://api.openai.com/v1")
                .jsonPath("$.stream").isEqualTo(false)
                .jsonPath("$.maskedApiKey").isEqualTo("sk-h****3456")
                .returnResult();
        assertThat(new String(updated.getResponseBody(), StandardCharsets.UTF_8))
                .doesNotContain(plainKey);

        StoredModelConfig stored = new JdbcModelConfigStore(
                        new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource))
                .findDefault()
                .orElseThrow();
        assertThat(stored.apiKeyEncrypted()).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(stored.apiKeyEncrypted()).doesNotContain(plainKey);

        // GET 与 POST /refresh 均返回数据库配置的脱敏信息
        client.get().uri("/api/model/config")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.source").isEqualTo("DATABASE")
                .jsonPath("$.modelName").isEqualTo("gpt-4.1-mini");
        client.post().uri("/api/model/config/refresh")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.active").isEqualTo(true)
                .jsonPath("$.source").isEqualTo("DATABASE");

        // 非法参数由全局异常处理器返回统一错误体与 400，且不改变当前配置
        client.put().uri("/api/model/config")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"provider\":\"unknown\",\"modelName\":\"bad\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT")
                .jsonPath("$.message").isNotEmpty()
                .jsonPath("$.traceId").isEqualTo("")
                .jsonPath("$.error").doesNotExist();

        // DELETE 清除数据库配置，回退到 demo.model.*
        client.delete().uri("/api/model/config")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.active").isEqualTo(true)
                .jsonPath("$.source").isEqualTo("PROPERTIES")
                .jsonPath("$.provider").isEqualTo("dashscope")
                .jsonPath("$.modelName").isEqualTo("qwen-fallback");
    }

    @Test
    void offlineStateShouldBeExposedAsInactiveResponse() {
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
        WebTestClient client = webTestClient(service);

        client.get().uri("/api/model/config")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.active").isEqualTo(false)
                .jsonPath("$.source").isEqualTo("NONE")
                .jsonPath("$.maskedApiKey").isEqualTo("");
    }

    @Test
    void malformedJsonShouldReturnUnifiedErrorBody() {
        SQLiteDataSource dataSource = dataSource("malformed-controller.db");
        WebTestClient client = webTestClient(service(dataSource));

        client.put().uri("/api/model/config")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{not-json")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT")
                .jsonPath("$.message").isNotEmpty()
                .jsonPath("$.traceId").isEqualTo("");
    }
}
