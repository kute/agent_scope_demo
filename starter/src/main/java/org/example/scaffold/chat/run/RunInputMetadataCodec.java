package org.example.scaffold.chat.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.attachment.AttachmentRef;
import org.example.scaffold.runtime.contract.AgentConfirmation;

/**
 * 输入消息元数据（{@code metadata_json}）的编码与确认决定解码。
 *
 * <p>元数据形如：
 * <pre>{"attachments":[{"id":"...","name":"a.png","mediaType":"image/png","size":123}],
 *      "confirmations":[{"toolCallId":"call_x","confirmed":true,"reason":null}]}</pre>
 *
 * <p>只保存低敏元数据，不保存工具入参与字节；附件解码仍由
 * {@code AttachmentMetadataCodec} 负责（字段结构保持不变），这里只负责写入与确认决定的读取。
 * 解码必须容错：历史数据、其它模块写入的元数据、被截断的 JSON 都不得导致接口报错。
 */
@Slf4j
public final class RunInputMetadataCodec {

    /** 元数据中的附件数组字段名（与 AttachmentMetadataCodec 保持一致）。 */
    private static final String FIELD_ATTACHMENTS = "attachments";

    /** 元数据中的确认决定数组字段名。 */
    private static final String FIELD_CONFIRMATIONS = "confirmations";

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
        boolean noAttachments = attachments == null || attachments.isEmpty();
        boolean noConfirmations = confirmations == null || confirmations.isEmpty();
        if (noAttachments && noConfirmations) {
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

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
