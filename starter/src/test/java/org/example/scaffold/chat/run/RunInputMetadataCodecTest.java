package org.example.scaffold.chat.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.example.scaffold.attachment.AttachmentMetadataCodec;
import org.example.scaffold.attachment.AttachmentRef;
import org.example.scaffold.runtime.contract.AgentConfirmation;
import org.junit.jupiter.api.Test;

/**
 * 输入消息元数据编解码测试：附件与确认决定共存、容错解码。
 */
class RunInputMetadataCodecTest {

    @Test
    void shouldReturnNullWhenNothingToEncode() {
        assertNull(RunInputMetadataCodec.encode(List.of(), List.of()));
        assertNull(RunInputMetadataCodec.encode(null, null));
    }

    @Test
    void shouldEncodeAttachmentsAndConfirmationsTogether() {
        AttachmentRef ref = new AttachmentRef("att-1", "a.png", "image/png", 12L, "/api/chat/attachments/att-1");

        String json = RunInputMetadataCodec.encode(
                List.of(ref), List.of(new AgentConfirmation("call-1", false, "不允许")));

        // 附件解码仍由 AttachmentMetadataCodec 负责，字段结构必须保持兼容。
        List<AttachmentRef> attachments = AttachmentMetadataCodec.decode(json);
        assertEquals(1, attachments.size());
        assertEquals("att-1", attachments.get(0).id());

        List<AgentConfirmation> confirmations = RunInputMetadataCodec.decodeConfirmations(json);
        assertEquals(1, confirmations.size());
        assertEquals("call-1", confirmations.get(0).toolCallId());
        assertEquals(false, confirmations.get(0).confirmed());
        assertEquals("不允许", confirmations.get(0).reason());
    }

    @Test
    void shouldDecodeTolerantly() {
        assertTrue(RunInputMetadataCodec.decodeConfirmations(null).isEmpty());
        assertTrue(RunInputMetadataCodec.decodeConfirmations("").isEmpty());
        assertTrue(RunInputMetadataCodec.decodeConfirmations("{ 不是 JSON").isEmpty());
        assertTrue(RunInputMetadataCodec.decodeConfirmations("{\"attachments\":[]}").isEmpty());
        // 缺少 toolCallId 或 confirmed 的条目被跳过，不影响其它条目。
        List<AgentConfirmation> decoded = RunInputMetadataCodec.decodeConfirmations(
                "{\"confirmations\":[{\"confirmed\":true},{\"toolCallId\":\"call-2\",\"confirmed\":true}]}");
        assertEquals(1, decoded.size());
        assertEquals("call-2", decoded.get(0).toolCallId());
        assertTrue(decoded.get(0).confirmed());
    }
}
