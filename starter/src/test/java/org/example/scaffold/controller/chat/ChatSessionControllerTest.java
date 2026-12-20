package org.example.scaffold.controller.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.scaffold.chat.RecordingRunQueue;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.chat.run.ChatRunService;
import org.example.scaffold.chat.session.ChatSessionService;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.controller.advice.GlobalExceptionHandler;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.persistence.session.JdbcChatSessionStore;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.sqlite.SQLiteDataSource;

/**
 * 会话管理 API 测试（WebTestClient）：列表排序与标题、新建标识不落库、删除与 404/409 归属校验、分页参数校验。
 */
class ChatSessionControllerTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final long T0 = 1_700_000_000_000L;
    private static final String DEFAULT_USER = "local-user";
    private static final String OTHER_USER = "other-user";

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private JdbcAgentRunStore runStore;
    private JdbcConversationMessageStore messageStore;
    private TestClock clock;
    private ChatRunService runService;
    private WebTestClient client;
    private final AtomicInteger sequence = new AtomicInteger();

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("controller-session.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        SensitiveTextCipher cipher = new SensitiveTextCipher(PASSWORD, SALT);
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        messageStore = new JdbcConversationMessageStore(jdbcTemplate, cipher);
        clock = new TestClock(T0);
        RunProperties properties = new RunProperties();
        properties.setDefaultUserId(DEFAULT_USER);
        runService = new ChatRunService(
                runStore,
                messageStore,
                new RecordingRunQueue(),
                new InMemoryRunEventLog(100, Duration.ofHours(2), clock),
                properties,
                null,
                new DataSourceTransactionManager(dataSource),
                clock);
        ChatSessionService sessionService = new ChatSessionService(
                new JdbcChatSessionStore(jdbcTemplate, cipher),
                runStore,
                new DataSourceTransactionManager(dataSource),
                clock);
        client = WebTestClient.bindToController(
                        new ChatSessionController(sessionService, properties))
                .controllerAdvice(new GlobalExceptionHandler())
                .webFilter(new TraceFilter())
                .build();
    }

    private AgentRunRecord createRun(String userId, String sessionId, String input) {
        int next = sequence.incrementAndGet();
        return runService.createRun(userId, sessionId, input, "idem-" + next, "trace-test").run();
    }

    private JsonNode getList(String query) throws Exception {
        byte[] body = client.get().uri("/api/chat/sessions" + query)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .returnResult()
                .getResponseBody();
        return objectMapper.readTree(new String(body, StandardCharsets.UTF_8));
    }

    @Test
    void listShouldReturnSessionsNewestFirstWithTitleAndActiveRun() throws Exception {
        AgentRunRecord first = createRun(DEFAULT_USER, "s-old", "第一个会话的问题");
        clock.advanceMillis(1_000L);
        createRun(DEFAULT_USER, "s-new", "第二个会话的问题\n带换行");
        // 其他用户的会话不应出现在列表中。
        createRun(OTHER_USER, "s-other", "别人的会话");

        JsonNode list = getList("");
        assertThat(list.path("hasMore").asBoolean()).isFalse();
        JsonNode items = list.path("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).path("sessionId").asText()).isEqualTo("s-new");
        assertThat(items.get(0).path("title").asText()).isEqualTo("第二个会话的问题 带换行");
        assertThat(items.get(0).path("running").asBoolean()).isTrue();
        assertThat(items.get(0).path("activeRunId").asText()).isNotBlank();
        assertThat(items.get(0).path("lastActiveAt").asLong()).isEqualTo(T0 + 1_000L);
        assertThat(items.get(1).path("sessionId").asText()).isEqualTo("s-old");
        assertThat(items.get(1).path("title").asText()).isEqualTo("第一个会话的问题");
        assertThat(items.get(1).path("activeRunId").asText()).isEqualTo(first.runId());

        // 分页：limit=1 时只返回最新一条，并提示还有更早的会话。
        JsonNode firstPage = getList("?limit=1");
        assertThat(firstPage.path("items")).hasSize(1);
        assertThat(firstPage.path("items").get(0).path("sessionId").asText()).isEqualTo("s-new");
        assertThat(firstPage.path("hasMore").asBoolean()).isTrue();

        JsonNode secondPage = getList("?limit=1&offset=1");
        assertThat(secondPage.path("items")).hasSize(1);
        assertThat(secondPage.path("items").get(0).path("sessionId").asText()).isEqualTo("s-old");
        assertThat(secondPage.path("hasMore").asBoolean()).isFalse();
    }

    @Test
    void createShouldAllocateSessionIdWithoutPersisting() throws Exception {
        byte[] created = client.post().uri("/api/chat/sessions")
                .exchange()
                .expectStatus().isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody();
        JsonNode body = objectMapper.readTree(new String(created, StandardCharsets.UTF_8));
        String sessionId = body.path("sessionId").asText();
        assertThat(sessionId).isNotBlank();
        assertThat(body.path("createdAt").asLong()).isEqualTo(T0);

        // 会话在首次创建 run 时才落库，空会话不会出现在列表中。
        JsonNode list = getList("");
        assertThat(list.path("items")).isEmpty();
        assertThat(runStore.existsBySessionAndUser(sessionId, DEFAULT_USER)).isFalse();
    }

    @Test
    void deleteShouldRemoveSessionAndRejectUnknownOrActiveSession() throws Exception {
        AgentRunRecord finished = createRun(DEFAULT_USER, "s-done", "待删除会话");
        runService.cancelRun(finished.runId(), DEFAULT_USER);
        createRun(DEFAULT_USER, "s-active", "运行中的会话");
        createRun(OTHER_USER, "s-foreign", "别人的会话");

        // 活跃 run 未收敛：409 且携带 activeRunId。
        client.delete().uri("/api/chat/sessions/s-active")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.code").isEqualTo("RUN_ALREADY_ACTIVE")
                .jsonPath("$.details.activeRunId").isNotEmpty();

        // 不存在或非本人：统一 404，避免资源枚举。
        client.delete().uri("/api/chat/sessions/s-missing")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");
        client.delete().uri("/api/chat/sessions/s-foreign")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");

        // 终态会话：204，且 run 与消息一并清理。
        client.delete().uri("/api/chat/sessions/s-done")
                .exchange()
                .expectStatus().isNoContent();
        assertThat(runStore.findById(finished.runId())).isEmpty();
        assertThat(messageStore.listBySession("s-done", null, null, 10)).isEmpty();
        assertThat(runStore.existsBySessionAndUser("s-done", DEFAULT_USER)).isFalse();

        JsonNode list = getList("");
        assertThat(list.path("items")).hasSize(1);
        assertThat(list.path("items").get(0).path("sessionId").asText()).isEqualTo("s-active");
    }

    @Test
    void listShouldRejectInvalidPagingParams() {
        client.get().uri("/api/chat/sessions?limit=abc")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");

        client.get().uri("/api/chat/sessions?offset=-1")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");

        client.get().uri("/api/chat/sessions?limit=0")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");

        client.get().uri("/api/chat/sessions?limit=101")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
    }
}
