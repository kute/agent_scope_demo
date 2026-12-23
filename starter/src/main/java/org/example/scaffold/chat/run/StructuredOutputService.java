package org.example.scaffold.chat.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentStructuredResult;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.springframework.http.HttpStatus;

/**
 * 结构化输出服务：校验输入与 JSON Schema，调用运行时把模型输出解析为结构化数据。
 *
 * <p>作为同步接口使用，不进入异步 run 队列；保留会话状态（AgentState 按 userId/sessionId 持久化），
 * 但不会写入 {@code conversation_message} 历史表，避免与现有异步 run 状态机耦合。
 */
@Slf4j
public class StructuredOutputService {

    /** 单次结构化输入最大字符数。 */
    private static final int MAX_INPUT_CHARS = 8000;

    /** JSON Schema 最大字符数。 */
    private static final int MAX_SCHEMA_CHARS = 8000;

    private final AgentRuntime agentRuntime;
    private final RunProperties properties;
    private final ObjectMapper objectMapper;

    /**
     * 创建结构化输出服务。
     *
     * @param agentRuntime  Agent 运行时
     * @param properties    运行配置
     * @param objectMapper  JSON 解析器
     */
    public StructuredOutputService(
            AgentRuntime agentRuntime, RunProperties properties, ObjectMapper objectMapper) {
        this.agentRuntime = agentRuntime;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行一次结构化输出调用。
     *
     * @param userId     当前用户标识
     * @param sessionId  会话标识
     * @param input      用户输入
     * @param schemaJson 目标 JSON Schema 字符串
     * @param traceId    链路标识，可为空
     * @return 结构化结果
     */
    public AgentStructuredResult execute(
            String userId, String sessionId, String input, String schemaJson, String traceId) {
        if (sessionId == null || sessionId.isBlank() || sessionId.length() > 191) {
            throw new IllegalArgumentException("sessionId 不能为空且长度不能超过 191");
        }
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("输入内容不能为空");
        }
        if (input.length() > MAX_INPUT_CHARS) {
            throw new IllegalArgumentException("输入内容超过长度上限 " + MAX_INPUT_CHARS + " 字符");
        }
        JsonNode schema = parseSchema(schemaJson);
        AgentCommand command = new AgentCommand(
                UUID.randomUUID().toString(),
                sessionId,
                userId,
                input,
                traceId,
                List.of(),
                List.of());
        try {
            AgentStructuredResult result = agentRuntime.callStructured(command, schema)
                    .block(properties.getRunTimeout() == null
                            ? Duration.ofMinutes(5)
                            : properties.getRunTimeout());
            if (result == null) {
                throw new ApiException(
                        ApiErrorCodes.INTERNAL_ERROR,
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "结构化输出执行失败");
            }
            log.info("[structured] 结构化输出完成：runId={}，sessionId={}，dataFields={}",
                    result.runId(), sessionId,
                    result.structuredData() == null ? 0 : result.structuredData().size());
            return result;
        } catch (ApiException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IllegalStateException e) {
            throw new ApiException(
                    ApiErrorCodes.INTERNAL_ERROR,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "结构化输出执行失败");
        } catch (RuntimeException e) {
            log.warn("[structured] 结构化输出异常：sessionId={}，error={}",
                    sessionId, e.getClass().getSimpleName());
            throw new ApiException(
                    ApiErrorCodes.INTERNAL_ERROR,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "结构化输出执行失败");
        }
    }

    private JsonNode parseSchema(String schemaJson) {
        if (schemaJson == null || schemaJson.isBlank()) {
            throw new IllegalArgumentException("schema 不能为空");
        }
        if (schemaJson.length() > MAX_SCHEMA_CHARS) {
            throw new IllegalArgumentException("schema 超过长度上限 " + MAX_SCHEMA_CHARS + " 字符");
        }
        try {
            JsonNode schema = objectMapper.readTree(schemaJson);
            if (schema == null || !schema.isObject()) {
                throw new IllegalArgumentException("schema 必须是 JSON 对象");
            }
            return schema;
        } catch (ApiException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("schema 不是合法 JSON");
        }
    }
}
