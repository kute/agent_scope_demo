package org.example.scaffold.chat.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.AgentStructuredResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

/** 结构化输出服务测试：Schema 校验、运行时调用与错误映射。 */
class StructuredOutputServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void shouldCallRuntimeWithParsedSchema() {
        AgentRuntime runtime = mock(AgentRuntime.class);
        when(runtime.callStructured(any(AgentCommand.class), any(JsonNode.class)))
                .thenReturn(Mono.just(new AgentStructuredResult(
                        "run-1", "reply-1", Map.of("answer", "ok"))));
        StructuredOutputService service =
                new StructuredOutputService(runtime, new RunProperties(), mapper);

        AgentStructuredResult result = service.execute(
                "u-1", "s-1", "请回答", "{\"type\":\"object\",\"properties\":{\"answer\":{\"type\":\"string\"}}}", "trace-1");

        assertEquals("ok", result.structuredData().get("answer"));
        ArgumentCaptor<JsonNode> schema = ArgumentCaptor.forClass(JsonNode.class);
        verify(runtime).callStructured(any(AgentCommand.class), schema.capture());
        assertEquals("object", schema.getValue().get("type").asText());
    }

    @Test
    void shouldRejectInvalidInputs() {
        AgentRuntime runtime = mock(AgentRuntime.class);
        StructuredOutputService service =
                new StructuredOutputService(runtime, new RunProperties(), mapper);
        assertThrows(IllegalArgumentException.class,
                () -> service.execute("u", "s", "hi", "not-json", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.execute("u", "s", "hi", "[]", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.execute("u", "s", " ", "{\"type\":\"object\"}", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.execute("u", " ", "hi", "{\"type\":\"object\"}", null));
        assertTrue(true);
    }

    @Test
    void shouldMapRuntimeFailureToApiException() {
        AgentRuntime runtime = mock(AgentRuntime.class);
        when(runtime.callStructured(any(AgentCommand.class), any(JsonNode.class)))
                .thenReturn(Mono.error(new IllegalStateException("模型未返回结构化数据")));
        StructuredOutputService service =
                new StructuredOutputService(runtime, new RunProperties(), mapper);

        assertThrows(ApiException.class,
                () -> service.execute("u", "s", "hi", "{\"type\":\"object\"}", null));
    }
}
