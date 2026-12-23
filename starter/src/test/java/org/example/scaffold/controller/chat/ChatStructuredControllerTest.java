package org.example.scaffold.controller.chat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.example.scaffold.chat.run.StructuredOutputService;
import org.example.scaffold.controller.advice.GlobalExceptionHandler;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.AgentStructuredResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/** 结构化输出接口测试（WebTestClient）：成功返回结构化数据，参数非法返回 400。 */
class ChatStructuredControllerTest {

    @Test
    void shouldReturnStructuredData() {
        AgentRuntime runtime = mock(AgentRuntime.class);
        when(runtime.callStructured(any(AgentCommand.class), any()))
                .thenReturn(Mono.just(new AgentStructuredResult(
                        "run-1", "reply-1", Map.of("answer", "ok"))));
        ObjectMapper mapper = new ObjectMapper();
        RunProperties properties = new RunProperties();
        StructuredOutputService service = new StructuredOutputService(runtime, properties, mapper);
        WebTestClient client = WebTestClient.bindToController(
                        new ChatStructuredController(service, properties))
                .controllerAdvice(new GlobalExceptionHandler())
                .build();

        client.post().uri("/api/chat/structured")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"sessionId":"s-1","input":"你好","schema":"{\\"type\\":\\"object\\"}"}
                        """)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.runId").isEqualTo("run-1")
                .jsonPath("$.data.answer").isEqualTo("ok");
    }

    @Test
    void shouldReturnBadRequestWhenSessionIdMissing() {
        AgentRuntime runtime = mock(AgentRuntime.class);
        ObjectMapper mapper = new ObjectMapper();
        RunProperties properties = new RunProperties();
        StructuredOutputService service = new StructuredOutputService(runtime, properties, mapper);
        WebTestClient client = WebTestClient.bindToController(
                        new ChatStructuredController(service, properties))
                .controllerAdvice(new GlobalExceptionHandler())
                .build();

        client.post().uri("/api/chat/structured")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"sessionId":"","input":"你好","schema":"{\\"type\\":\\"object\\"}"}
                        """)
                .exchange()
                .expectStatus().isBadRequest();
    }
}
