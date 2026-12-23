package org.example.scaffold.chat.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.attachment.AttachmentRef;
import org.example.scaffold.runtime.contract.AgentConfirmation;
import org.example.scaffold.runtime.contract.AgentExternalExecutionResult;
import org.example.scaffold.runtime.contract.AgentRequestTool;

/**
 * 输入消息元数据（{@code metadata_json}）的编码与确认决定解码。
 *
 * <p>元数据形如：
 * <pre>{"attachments":[{"id":"...","name":"a.png","mediaType":"image/png","size":123}],
 *      "confirmations":[{"toolCallId":"call_x","confirmed":true,"reason":null}]}</pre>
 *
 * <p>只保存低敏元数据（附件、确认决定、请求级工具定义与外部执行结果），不保存工具入参与字节；附件解码仍由
 * {@code AttachmentMetadataCodec} 负责（字段结构保持不变），这里只负责写入与确认决定的读取。
 * 解码必须容错：历史数据、其它模块写入的元数据、被截断的 JSON 都不得导致接口报错。
 */
@Slf4j
public final class RunInputMetadataCodec {

    /** 元数据中的附件数组字段名（与 AttachmentMetadataCodec 保持一致）。 */
    private static final String FIELD_ATTACHMENTS = "attachments";

    /** 元数据中的确认决定数组字段名。 */
    private static final String FIELD_CONFIRMATIONS = "confirmations";

    /** 元数据中的请求级工具定义字段名。 */
    private static final String FIELD_REQUEST_TOOLS = "requestTools";

    /** 元数据中的外部执行结果字段名。 */
    private static final String FIELD_EXTERNAL_EXECUTIONS = "externalExecutions";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private RunInputMetadataCodec() {
    }

    /**
     * 编码附件引用与确认决定。
     *
     * @param attachments   附件引用，可为空
     * @param confirmations 确认决定，可为空
     * @return 元数据 JSON；两者都为空时返回 {@code null}
     */
    public static String encode(List<AttachmentRef> attachments, List<AgentConfirmation> confirmations) {
        return encode(attachments, confirmations, List.of(), List.of());
    }

    /**
     * 编码附件引用、确认决定、请求级工具与外部执行结果。
     *
     * @param attachments        附件引用，可为空
     * @param confirmations      确认决定，可为空
     * @param requestTools       请求级工具，可为空
     * @param externalExecutions 外部执行结果，可为空
     * @return 元数据 JSON；全部为空时返回 {@code null}
     */
    public static String encode(
            List<AttachmentRef> attachments,
            List<AgentConfirmation> confirmations,
            List<AgentRequestTool> requestTools,
            List<AgentExternalExecutionResult> externalExecutions) {
        boolean noAttachments = attachments == null || attachments.isEmpty();
        boolean noConfirmations = confirmations == null || confirmations.isEmpty();
        boolean noRequestTools = requestTools == null || requestTools.isEmpty();
        boolean noExternalExecutions = externalExecutions == null || externalExecutions.isEmpty();
        if (noAttachments && noConfirmations && noRequestTools && noExternalExecutions) {
            return null;
        }
        ObjectNode root = MAPPER.createObjectNode();
        if (!noAttachments) {
            ArrayNode array = root.putArray(FIELD_ATTACHMENTS);
            for (AttachmentRef ref : attachments) {
                ObjectNode item = array.addObject();
                item.put("id", ref.id());
                item.put("name", ref.name());
                item.put("mediaType", ref.mediaType());
                item.put("size", ref.size());
            }
        }
        if (!noConfirmations) {
            ArrayNode array = root.putArray(FIELD_CONFIRMATIONS);
            for (AgentConfirmation confirmation : confirmations) {
                ObjectNode item = array.addObject();
                item.put("toolCallId", confirmation.toolCallId());
                item.put("confirmed", confirmation.confirmed());
                if (confirmation.reason() != null) {
                    item.put("reason", confirmation.reason());
                }
            }
        }
        if (!noRequestTools) {
            ArrayNode array = root.putArray(FIELD_REQUEST_TOOLS);
            for (AgentRequestTool tool : requestTools) {
                ObjectNode item = array.addObject();
                item.put("name", tool.name());
                item.put("description", tool.description());
                item.set("parameters", MAPPER.valueToTree(tool.parameters()));
            }
        }
        if (!noExternalExecutions) {
            ArrayNode array = root.putArray(FIELD_EXTERNAL_EXECUTIONS);
            for (AgentExternalExecutionResult result : externalExecutions) {
                ObjectNode item = array.addObject();
                item.put("toolCallId", result.toolCallId());
                if (result.name() != null) {
                    item.put("name", result.name());
                }
                item.put("output", result.output());
                item.put("success", result.success());
            }
        }
        return root.toString();
    }

    /**
     * 从消息元数据 JSON 解码确认决定。
     *
     * @param metadataJson 元数据 JSON，可为空
     * @return 确认决定列表；无确认或解析失败时返回空列表
     */
    public static List<AgentConfirmation> decodeConfirmations(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = MAPPER.readTree(metadataJson);
            JsonNode array = root == null ? null : root.get(FIELD_CONFIRMATIONS);
            if (array == null || !array.isArray()) {
                return List.of();
            }
            List<AgentConfirmation> confirmations = new ArrayList<>(array.size());
            for (JsonNode item : array) {
                String toolCallId = text(item, "toolCallId");
                if (toolCallId == null || toolCallId.isBlank()) {
                    continue;
                }
                JsonNode confirmed = item.get("confirmed");
                confirmations.add(new AgentConfirmation(
                        toolCallId,
                        confirmed != null && confirmed.asBoolean(false),
                        text(item, "reason")));
            }
            return List.copyOf(confirmations);
        } catch (Exception e) {
            log.warn("[confirm] 解析消息确认元数据失败，已降级为无确认：error={}",
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    /**
     * 从消息元数据 JSON 解码请求级工具定义。
     *
     * @param metadataJson 元数据 JSON，可为空
     * @return 请求级工具列表；无或解析失败时返回空列表
     */
    public static List<AgentRequestTool> decodeRequestTools(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = MAPPER.readTree(metadataJson);
            JsonNode array = root == null ? null : root.get(FIELD_REQUEST_TOOLS);
            if (array == null || !array.isArray()) {
                return List.of();
            }
            List<AgentRequestTool> tools = new ArrayList<>(array.size());
            for (JsonNode item : array) {
                String name = text(item, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                Map<String, Object> parameters = new LinkedHashMap<>();
                JsonNode params = item.get("parameters");
                if (params != null && params.isObject()) {
                    Map<?, ?> raw = MAPPER.convertValue(params, Map.class);
                    for (Map.Entry<?, ?> entry : raw.entrySet()) {
                        if (entry.getKey() != null) {
                            parameters.put(String.valueOf(entry.getKey()), entry.getValue());
                        }
                    }
                }
                tools.add(new AgentRequestTool(name, text(item, "description"), parameters));
            }
            return List.copyOf(tools);
        } catch (Exception e) {
            log.warn("[request-tool] 解析请求级工具元数据失败，已忽略：error={}",
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    /**
     * 从消息元数据 JSON 解码外部执行工具结果。
     *
     * @param metadataJson 元数据 JSON，可为空
     * @return 外部执行结果列表；无或解析失败时返回空列表
     */
    public static List<AgentExternalExecutionResult> decodeExternalExecutions(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = MAPPER.readTree(metadataJson);
            JsonNode array = root == null ? null : root.get(FIELD_EXTERNAL_EXECUTIONS);
            if (array == null || !array.isArray()) {
                return List.of();
            }
            List<AgentExternalExecutionResult> results = new ArrayList<>(array.size());
            for (JsonNode item : array) {
                String toolCallId = text(item, "toolCallId");
                if (toolCallId == null || toolCallId.isBlank()) {
                    continue;
                }
                JsonNode success = item.get("success");
                results.add(new AgentExternalExecutionResult(
                        toolCallId,
                        text(item, "name"),
                        text(item, "output"),
                        success == null || success.asBoolean(true)));
            }
            return List.copyOf(results);
        } catch (Exception e) {
            log.warn("[external] 解析外部执行结果元数据失败，已忽略：error={}",
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
