package org.example.scaffold.controller.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.scaffold.auth.ApiKeyIdentityProvider;
import org.example.scaffold.auth.AuthWebFilter;
import org.example.scaffold.chat.RecordingRunQueue;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventType;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.chat.run.ChatRunService;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.chat.sse.RunSseService;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.controller.advice.GlobalExceptionHandler;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.message.ConversationMessage;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.AuthProperties;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.sqlite.SQLiteDataSource;

/**
 * Run API / SSE 控制器测试（WebTestClient）：创建 202/200、查询、取消、历史分页、鉴权 401/归属 404、
 * SSE 响应头与帧格式、流开始前错误 JSON 契约。
 */
class ChatRunControllerTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";
    private static final String API_KEY = "test-api-key-123456";
    private static final long T0 = 1_700_000_000_000L;
    private static final String DEFAULT_USER = "local-user";
    private static final String TRACE = "trace-http";

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private JdbcAgentRunStore runStore;
    private JdbcConversationMessageStore messageStore;
    private TestClock clock;
    private RunProperties properties;
    private InMemoryRunEventLog eventLog;
    private RecordingRunQueue queue;
    private ChatRunService runService;
    private RunSseService sseService;
    private WebTestClient client;
    private final AtomicInteger sequence = new AtomicInteger();

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("controller-chat.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        runStore = new JdbcAgentRunStore(jdbcTemplate);
        messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        clock = new TestClock(T0);
        properties = new RunProperties();
        properties.setDefaultUserId(DEFAULT_USER);
        properties.setSseHeartbeat(Duration.ZERO);
        properties.setSseIdleDbCheck(Duration.ZERO);
        eventLog = new InMemoryRunEventLog(100, Duration.ofHours(2), clock);
        queue = new RecordingRunQueue();
        runService = new ChatRunService(
                runStore,
                messageStore,
                queue,
                eventLog,
                properties,
                null,
                new DataSourceTransactionManager(dataSource),
                clock);
        sseService = new RunSseService(runService, eventLog, properties);
        ChatRunController controller =
                new ChatRunController(runService, sseService, properties, objectMapper);
        client = WebTestClient.bindToController(controller)
                .controllerAdvice(new GlobalExceptionHandler())
                .webFilter(new TraceFilter())
                .build();
    }

    private AgentRunRecord createDirect(String userId, String sessionId, String input) {
        int next = sequence.incrementAndGet();
        return runService.createRun(
                        userId, sessionId, input, "direct-" + next, TRACE)
                .run();
    }

    private JsonNode json(byte[] body) throws Exception {
        return objectMapper.readTree(new String(body, StandardCharsets.UTF_8));
    }

    private JsonNode postCreate(String sessionId, String input, String idempotencyKey)
            throws Exception {
        String body = """
                {"sessionId":"%s","input":"%s","idempotencyKey":"%s"}
                """.formatted(sessionId, input, idempotencyKey);
        byte[] response = client.post().uri("/api/chat/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().value(status -> assertThat(status).isIn(200, 202))
                .expectBody()
                .returnResult()
                .getResponseBody();
        return json(response);
    }

    @Test
    void createRunShouldReturn202Then200IdempotentlyAndRejectConflicts() throws Exception {
        String input = "你好，请帮我总结";
        String payload = """
                {"sessionId":"s-create","input":"%s","idempotencyKey":"idem-create-1"}
                """.formatted(input);

        byte[] first = client.post().uri("/api/chat/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(payload)
                .exchange()
                .expectStatus().isAccepted()
                .expectBody()
                .returnResult()
                .getResponseBody();
        String firstBody = new String(first, StandardCharsets.UTF_8);
        assertThat(firstBody).doesNotContain(input).doesNotContain("ENC1:");
        JsonNode created = json(first);
        String runId = created.path("runId").asText();
        assertThat(runId).isNotBlank();
        assertThat(created.path("sessionId").asText()).isEqualTo("s-create");
        assertThat(created.path("status").asText()).isEqualTo("QUEUED");
        assertThat(created.path("streamUrl").asText())
                .isEqualTo("/api/chat/runs/" + runId + "/stream");
        assertThat(created.path("createdAt").asLong()).isEqualTo(T0);

        // 相同幂等键与请求体：200 返回同一 run，不重复入队
        byte[] replay = client.post().uri("/api/chat/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(payload)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .returnResult()
                .getResponseBody();
        assertThat(json(replay).path("runId").asText()).isEqualTo(runId);
        assertThat(queue.commands()).hasSize(1);

        // 同会话不同幂等键：409 RUN_ALREADY_ACTIVE 且携带 activeRunId
        client.post().uri("/api/chat/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"sessionId":"s-create","input":"另一个任务","idempotencyKey":"idem-create-2"}
                        """)
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("RUN_ALREADY_ACTIVE")
                .jsonPath("$.details.activeRunId").isEqualTo(runId)
                .jsonPath("$.traceId").isNotEmpty();

        // 相同幂等键不同请求：409 IDEMPOTENCY_CONFLICT
        client.post().uri("/api/chat/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"sessionId":"s-create","input":"被篡改的输入","idempotencyKey":"idem-create-1"}
                        """)
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.code").isEqualTo("IDEMPOTENCY_CONFLICT");

        // 请求体校验失败：400 INVALID_ARGUMENT 统一错误体
        client.post().uri("/api/chat/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"sessionId\":\"\",\"input\":\"\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT")
                .jsonPath("$.traceId").isNotEmpty();
    }

    @Test
    void getRunShouldExposeStatusWithoutSensitiveContentAndEnforceOwnership() throws Exception {
        String input = "敏感输入正文不应出现在查询响应";
        byte[] created = client.post().uri("/api/chat/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"sessionId":"s-get","input":"%s"}
                        """.formatted(input))
                .exchange()
                .expectStatus().isAccepted()
                .expectBody()
                .returnResult()
                .getResponseBody();
        String runId = json(created).path("runId").asText();

        byte[] body = client.get().uri("/api/chat/runs/{runId}", runId)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .returnResult()
                .getResponseBody();
        String raw = new String(body, StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain(input).doesNotContain("ENC1:");
        JsonNode node = json(body);
        assertThat(node.path("runId").asText()).isEqualTo(runId);
        assertThat(node.path("sessionId").asText()).isEqualTo("s-get");
        assertThat(node.path("status").asText()).isEqualTo("QUEUED");
        assertThat(node.path("maxAttempts").asInt()).isEqualTo(3);
        assertThat(node.path("cancelRequested").asBoolean()).isFalse();
        assertThat(node.path("inputMessageId").asText()).isNotBlank();
        assertThat(node.path("traceId").asText()).isNotBlank();

        // 其他用户的 run 对当前用户表现为 404，不泄露存在性
        AgentRunRecord other = createDirect("other-user", "s-other", "他人任务");
        client.get().uri("/api/chat/runs/{runId}", other.runId())
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("RUN_NOT_FOUND");
    }

    @Test
    void cancelRunShouldReturn200ForQueuedAnd202ForRunningAndBeIdempotent() throws Exception {
        // QUEUED 直接终态 -> 200
        String queuedRunId = postCreate("s-cancel-q", "排队取消", "idem-cancel-q")
                .path("runId").asText();
        client.post().uri("/api/chat/runs/{runId}/cancel", queuedRunId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.runId").isEqualTo(queuedRunId)
                .jsonPath("$.status").isEqualTo("CANCELLED")
                .jsonPath("$.accepted").isEqualTo(false);
        assertThat(runStore.findById(queuedRunId).orElseThrow().status())
                .isEqualTo(RunStatus.CANCELLED);

        // 已终态重复取消：仍为 200 且不追加事件
        int eventsAfterFirstCancel = eventLog.snapshot().size();
        client.post().uri("/api/chat/runs/{runId}/cancel", queuedRunId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CANCELLED")
                .jsonPath("$.accepted").isEqualTo(false);
        assertThat(eventLog.snapshot()).hasSize(eventsAfterFirstCancel);

        // RUNNING 取消：写 cancel_requested 并返回 202
        String runningRunId = postCreate("s-cancel-r", "执行中取消", "idem-cancel-r")
                .path("runId").asText();
        long now = clock.millis();
        assertThat(runStore.markRunning(runningRunId, "worker-1", now + 60_000L, now))
                .isTrue();
        client.post().uri("/api/chat/runs/{runId}/cancel", runningRunId)
                .exchange()
                .expectStatus().isAccepted()
                .expectBody()
                .jsonPath("$.runId").isEqualTo(runningRunId)
                .jsonPath("$.status").isEqualTo("RUNNING")
                .jsonPath("$.accepted").isEqualTo(true)
                .jsonPath("$.cancelRequested").isEqualTo(true);
        assertThat(runStore.findById(runningRunId).orElseThrow().cancelRequested()).isTrue();

        // 重复取消仍幂等返回 202
        client.post().uri("/api/chat/runs/{runId}/cancel", runningRunId)
                .exchange()
                .expectStatus().isAccepted()
                .expectBody()
                .jsonPath("$.cancelRequested").isEqualTo(true);

        // 非本人 run：404
        AgentRunRecord other = createDirect("other-user", "s-cancel-other", "他人取消");
        client.post().uri("/api/chat/runs/{runId}/cancel", other.runId())
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("RUN_NOT_FOUND");
    }

    @Test
    void listMessagesShouldPaginateAndValidateOwnershipAndLimit() throws Exception {
        AgentRunRecord seed = createDirect(DEFAULT_USER, "s-history", "种子消息");

        messageStore.save(new ConversationMessage(
                "msg-a", "s-history", seed.runId(), DEFAULT_USER, "ASSISTANT",
                "第一条", "text", null, T0 + 1));
        messageStore.save(new ConversationMessage(
                "msg-b", "s-history", seed.runId(), DEFAULT_USER, "ASSISTANT",
                "第二条", "text", null, T0 + 2));
        messageStore.save(new ConversationMessage(
                "msg-c", "s-history", seed.runId(), DEFAULT_USER, "ASSISTANT",
                "第三条", "text", null, T0 + 3));

        JsonNode page1 = client.get()
                .uri("/api/chat/sessions/s-history/messages?limit=2")
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class)
                .returnResult()
                .getResponseBody();
        assertThat(page1).isNotNull();
        assertThat(page1.path("items")).hasSize(2);
        assertThat(page1.path("items").get(0).path("messageId").asText()).isEqualTo("msg-c");
        assertThat(page1.path("items").get(1).path("messageId").asText()).isEqualTo("msg-b");
        String nextBefore = page1.path("nextBefore").asText();
        assertThat(nextBefore).contains(":");

        String page2Uri = UriComponentsBuilder.fromPath("/api/chat/sessions/s-history/messages")
                .queryParam("limit", 2)
                .queryParam("before", nextBefore)
                .build()
                .encode()
                .toUriString();
        JsonNode page2 = client.get().uri(page2Uri)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class)
                .returnResult()
                .getResponseBody();
        assertThat(page2).isNotNull();
        assertThat(page2.path("items")).hasSize(2);
        assertThat(page2.path("items").get(0).path("messageId").asText()).isEqualTo("msg-a");
        assertThat(page2.path("items").get(0).path("role").asText()).isEqualTo("ASSISTANT");
        assertThat(page2.path("items").get(1).path("content").asText()).isEqualTo("种子消息");
        assertThat(page2.path("nextBefore").isNull()).isTrue();

        // 非本人会话：404；limit 非法/越界：400
        createDirect("other-user", "s-history-other", "他人会话");
        client.get().uri("/api/chat/sessions/s-history-other/messages")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");
        client.get().uri("/api/chat/sessions/s-history/messages?limit=abc")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
        client.get().uri("/api/chat/sessions/s-history/messages?limit=101")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
    }

    @Test
    void streamShouldReplayEventsWithSseHeadersAndTerminalFrame() throws Exception {
        String input = "SSE 订阅任务输入";
        String runId = postCreate("s-sse", input, "idem-sse").path("runId").asText();
        eventLog.append(RunEvent.started(runId, "s-sse", TRACE)); // 0:0
        eventLog.append(RunEvent.content(runId, "模型输出")); // 0:1
        eventLog.append(RunEvent.completed(
                runId, RunStatus.COMPLETED.name(), "{\"tokens\":2}", "msg-out")); // 0:2

        byte[] body = client.get().uri("/api/chat/runs/{runId}/stream", runId)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .expectHeader().valueEquals("Cache-Control", "no-cache")
                .expectHeader().valueEquals("X-Accel-Buffering", "no")
                .expectBody()
                .returnResult()
                .getResponseBody();
        String raw = new String(body, StandardCharsets.UTF_8);
        assertThat(raw)
                .contains("id:0:0")
                .contains("event:run_started")
                .contains("id:0:1")
                .contains("event:content")
                .contains("模型输出")
                .contains("id:0:2")
                .contains("event:run_completed")
                .contains("\"outputMessageId\":\"msg-out\"")
                .doesNotContain(input);
        assertThat(raw.indexOf("event:run_started")).isLessThan(raw.indexOf("event:content"));
        assertThat(raw.indexOf("event:content")).isLessThan(raw.indexOf("event:run_completed"));
    }

    @Test
    void streamErrorsBeforeStartShouldReturnJsonHttpErrors() throws Exception {
        String runId = postCreate("s-sse-error", "错误契约任务", "idem-sse-err")
                .path("runId").asText();

        // 游标格式非法：即便 Accept: text/event-stream 也返回 400 JSON
        client.get().uri("/api/chat/runs/{runId}/stream?lastEventId=bad-cursor", runId)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_EVENT_CURSOR");

        // 原文生 Last-Event-ID 非法同样 400
        client.get().uri("/api/chat/runs/{runId}/stream", runId)
                .header("Last-Event-ID", "1:0")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_EVENT_CURSOR");

        // 事件超过保留窗口：游标过期返回 410 EVENT_CURSOR_EXPIRED
        for (int i = 0; i < 101; i++) {
            eventLog.append(RunEvent.content("filler-run", "x"));
        }
        client.get().uri("/api/chat/runs/{runId}/stream", runId)
                .header("Last-Event-ID", "0:0")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus().isEqualTo(410)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("EVENT_CURSOR_EXPIRED");

        // 非本人 run 的 stream：404 JSON
        AgentRunRecord other = createDirect("other-user", "s-sse-other", "他人流");
        client.get().uri("/api/chat/runs/{runId}/stream", other.runId())
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("RUN_NOT_FOUND");
    }

    @Test
    void authEnabledShouldReturn401ForMissingKeyAndBindIdentityToRunOwner() throws Exception {
        AuthProperties authProperties = new AuthProperties();
        authProperties.setEnabled(true);
        authProperties.setApiKey(API_KEY);
        authProperties.setApiKeyUserId("alice");
        authProperties.setApiKeyRoles(List.of("USER"));
        AuthWebFilter authFilter = new AuthWebFilter(
                new ApiKeyIdentityProvider(authProperties), objectMapper, authProperties);
        WebTestClient authClient = WebTestClient.bindToController(
                        new ChatRunController(runService, sseService, properties, objectMapper))
                .controllerAdvice(new GlobalExceptionHandler())
                .webFilter(new TraceFilter())
                .webFilter(authFilter)
                .build();

        // 未携带凭据：401 AUTH_REQUIRED + 统一 JSON 错误体，且不泄露密钥
        client.get().uri("/api/chat/runs/missing")
                .exchange()
                .expectStatus().isNotFound();

        authClient.get().uri("/api/chat/runs/missing")
                .header("X-Trace-Id", "trace-auth")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo("AUTH_REQUIRED")
                .jsonPath("$.traceId").isEqualTo("trace-auth");

        // 携带合法 X-API-Key：以认证身份 alice 创建 run，随后可查询
        byte[] created = authClient.post().uri("/api/chat/runs")
                .header("X-API-Key", API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"sessionId":"s-auth","input":"鉴权任务","idempotencyKey":"idem-auth"}
                        """)
                .exchange()
                .expectStatus().isAccepted()
                .expectBody()
                .returnResult()
                .getResponseBody();
        String runId = json(created).path("runId").asText();
        assertThat(runStore.findById(runId).orElseThrow().userId()).isEqualTo("alice");

        authClient.get().uri("/api/chat/runs/{runId}", runId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + API_KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.runId").isEqualTo(runId);
        authClient.get().uri("/api/chat/runs/{runId}", runId)
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.code").isEqualTo("AUTH_REQUIRED");
    }
}
