package org.example.scaffold.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 消息元数据中的附件引用编解码测试：往返一致性与异常输入降级。
 */
class AttachmentMetadataCodecTest {

    @Test
    void shouldRoundTrip() {
        List<AttachmentRef> refs = List.of(
                new AttachmentRef("a-1", "截图.png", "image/png", 2048, null),
                new AttachmentRef("a-2", "说明.md", "text/markdown", 12, null));

        String json = AttachmentMetadataCodec.encode(refs);
        List<AttachmentRef> decoded = AttachmentMetadataCodec.decode(json);

        assertEquals(2, decoded.size());
        assertEquals("a-1", decoded.get(0).id());
        assertEquals("截图.png", decoded.get(0).name());
        assertEquals("image/png", decoded.get(0).mediaType());
        assertEquals(2048, decoded.get(0).size());
        assertEquals("/api/chat/attachments/a-1", decoded.get(0).url());
        assertTrue(decoded.get(0).isImage());
        assertTrue(!decoded.get(1).isImage());
    }

    @Test
    void shouldReturnNullForEmpty() {
        assertNull(AttachmentMetadataCodec.encode(List.of()));
        assertNull(AttachmentMetadataCodec.encode(null));
    }

    @Test
    void shouldDegradeOnInvalidInput() {
        assertEquals(List.of(), AttachmentMetadataCodec.decode(null));
        assertEquals(List.of(), AttachmentMetadataCodec.decode("   "));
        assertEquals(List.of(), AttachmentMetadataCodec.decode("not-json"));
        assertEquals(List.of(), AttachmentMetadataCodec.decode("{\"other\":1}"));
        // 缺 id 的条目应被跳过
        assertEquals(List.of(), AttachmentMetadataCodec.decode("{\"attachments\":[{\"name\":\"x\"}]}"));
    }

    @Test
    void shouldSkipEntriesWithoutId() {
        List<AttachmentRef> decoded = AttachmentMetadataCodec.decode(
                "{\"attachments\":[{\"name\":\"x\"},{\"id\":\"ok\",\"name\":\"y\",\"mediaType\":\"text/plain\",\"size\":3}]}");

        assertEquals(1, decoded.size());
        assertEquals("ok", decoded.get(0).id());
    }
}
