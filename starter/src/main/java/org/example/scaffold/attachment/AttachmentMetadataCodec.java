package org.example.scaffold.attachment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * 消息元数据中的附件引用编解码。
 *
 * <p>约定：会话消息的 {@code metadata_json} 形如
 * <pre>{"attachments":[{"id":"...","name":"a.png","mediaType":"image/png","size":123}]}</pre>
 * 只保存低敏元数据（标识、文件名、类型、大小），不保存字节，也不保存存储路径。
 *
 * <p>解码必须容错：历史数据、其它模块写入的元数据、被截断的 JSON 都不得导致接口报错，
 * 解析失败一律降级为「无附件」。
 */
@Slf4j
public final class AttachmentMetadataCodec {

    /** 元数据中的附件数组字段名。 */
    private static final String FIELD_ATTACHMENTS = "attachments";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AttachmentMetadataCodec() {
    }

    /**
     * 编码附件引用为消息元数据 JSON。
     *
     * @param refs 附件引用，可为空
     * @return 元数据 JSON；无附件时返回 {@code null}
     */
    public static String encode(List<AttachmentRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return null;
        }
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode array = root.putArray(FIELD_ATTACHMENTS);
        for (AttachmentRef ref : refs) {
            ObjectNode item = array.addObject();
            item.put("id", ref.id());
            item.put("name", ref.name());
            item.put("mediaType", ref.mediaType());
            item.put("size", ref.size());
        }
        return root.toString();
    }

    /**
     * 从消息元数据 JSON 解码附件引用。
     *
     * @param metadataJson 元数据 JSON，可为空
     * @return 附件引用列表；无附件或解析失败时返回空列表
     */
    public static List<AttachmentRef> decode(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = MAPPER.readTree(metadataJson);
            JsonNode array = root == null ? null : root.get(FIELD_ATTACHMENTS);
            if (array == null || !array.isArray()) {
                return List.of();
            }
            List<AttachmentRef> refs = new ArrayList<>(array.size());
            for (JsonNode item : array) {
                String id = text(item, "id");
                if (id == null) {
                    continue;
                }
                refs.add(new AttachmentRef(
                        id,
                        text(item, "name"),
                        text(item, "mediaType"),
                        item.has("size") ? item.get("size").asLong(0L) : 0L,
                        AttachmentRef.defaultUrl(id)));
            }
            return List.copyOf(refs);
        } catch (Exception e) {
            log.warn("[attachment] 解析消息附件元数据失败，已降级为无附件：error={}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
