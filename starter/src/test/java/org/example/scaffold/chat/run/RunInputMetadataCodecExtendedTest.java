package org.example.scaffold.chat.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.example.scaffold.runtime.contract.AgentExternalExecutionResult;
import org.example.scaffold.runtime.contract.AgentRequestTool;
import org.junit.jupiter.api.Test;

/** 输入元数据扩展测试：请求级工具与外部执行结果往返编解码。 */
class RunInputMetadataCodecExtendedTest {

    @Test
    void shouldRoundTripRequestToolsAndExternalExecutions() {
        List<AgentRequestTool> tools = List.of(new AgentRequestTool(
                "lookup_weather", "查询天气",
                Map.of("type", "object", "properties", Map.of("city", Map.of("type", "string")))));
        List<AgentExternalExecutionResult> results = List.of(
                new AgentExternalExecutionResult("call-1", "external_sync", "ok", true),
                new AgentExternalExecutionResult("call-2", null, "failed", false));

        String json = RunInputMetadataCodec.encode(List.of(), List.of(), tools, results);

        List<AgentRequestTool> decodedTools = RunInputMetadataCodec.decodeRequestTools(json);
        assertEquals(1, decodedTools.size());
        assertEquals("lookup_weather", decodedTools.get(0).name());
        assertEquals("查询天气", decodedTools.get(0).description());
        assertEquals("object", decodedTools.get(0).parameters().get("type"));

        List<AgentExternalExecutionResult> decodedResults =
                RunInputMetadataCodec.decodeExternalExecutions(json);
        assertEquals(2, decodedResults.size());
        assertEquals("call-1", decodedResults.get(0).toolCallId());
        assertTrue(decodedResults.get(0).success());
        assertEquals("failed", decodedResults.get(1).output());
        assertEquals(false, decodedResults.get(1).success());
        assertTrue(RunInputMetadataCodec.decodeRequestTools("bad").isEmpty());
        assertTrue(RunInputMetadataCodec.decodeExternalExecutions(null).isEmpty());
    }
}
