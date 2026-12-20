package org.example.scaffold.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.scaffold.properties.AttachmentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;

/**
 * 附件服务测试：上传校验、归属隔离、数量上限与删除。
 */
class AttachmentServiceTest {

    /** 内存元数据存储，避免依赖数据库。 */
    private static final class InMemoryStore implements AttachmentStore {

        private final Map<String, AttachmentRecord> rows = new LinkedHashMap<>();

        @Override
        public void insert(AttachmentRecord record) {
            rows.put(record.attachmentId(), record);
        }

        @Override
        public Optional<AttachmentRecord> findById(String attachmentId) {
            return Optional.ofNullable(rows.get(attachmentId));
        }

        @Override
        public void delete(String attachmentId) {
            rows.remove(attachmentId);
        }

        int size() {
            return rows.size();
        }
    }

    private AttachmentProperties properties;
    private InMemoryStore store;
    private AttachmentService service;

    @BeforeEach
    void setUp(@TempDir Path dir) {
        properties = new AttachmentProperties();
        properties.setLocalDir(dir.toString());
        properties.setMaxFileSize(DataSize.ofKilobytes(1));
        properties.setMaxFilesPerMessage(2);
        store = new InMemoryStore();
        service = new AttachmentService(properties, new LocalFileAttachmentStorage(dir.toString()), store);
    }

    @Test
    void shouldUploadAndLoad() {
        AttachmentRef ref = service.upload(
                "u-1", "s-1", "截图.PNG", "image/png", new byte[] {1, 2, 3});

        assertTrue(ref.isImage());
        assertEquals("截图.PNG", ref.name());
        assertEquals(3, ref.size());
        assertEquals(1, store.size());

        AttachmentService.ResolvedAttachment resolved = service.load("u-1", ref.id());
        assertEquals(3, resolved.data().length);
        assertEquals("image/png", resolved.ref().mediaType());
    }

    @Test
    void shouldRejectEmptyAndOversizedUpload() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.upload("u-1", null, "a.txt", "text/plain", new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.upload("u-1", null, "a.txt", "text/plain", new byte[2048]));
        assertEquals(0, store.size(), "校验失败不应写入元数据");
    }

    @Test
    void shouldStripPathFromFileName() {
        AttachmentRef ref = service.upload(
                "u-1", null, "C:\\temp\\evil/../a.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8));

        assertEquals("a.txt", ref.name());
    }

    @Test
    void shouldIsolateOwnership() {
        AttachmentRef ref = service.upload("u-1", null, "a.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8));

        assertThrows(IllegalArgumentException.class, () -> service.load("u-2", ref.id()));
        assertThrows(IllegalArgumentException.class, () -> service.requireOwned("u-2", ref.id()));
    }

    @Test
    void shouldEnforceMaxFilesPerMessage() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ids.add(service.upload("u-1", null, "a" + i + ".txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8)).id());
        }

        assertThrows(IllegalArgumentException.class, () -> service.requireOwned("u-1", ids));

        ids.remove(2);
        assertEquals(2, service.requireOwned("u-1", ids).size());
        // 重复标识应去重
        assertEquals(2, service.requireOwned("u-1", List.of(ids.get(0), ids.get(0), ids.get(1))).size());
    }

    @Test
    void shouldDeleteBytesAndMetadata() {
        AttachmentRef ref = service.upload("u-1", null, "a.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8));

        service.delete("u-1", ref.id());

        assertEquals(0, store.size());
        assertThrows(IllegalArgumentException.class, () -> service.load("u-1", ref.id()));
    }

    @Test
    void shouldRejectWhenDisabled() {
        properties.setEnabled(false);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.upload("u-1", null, "a.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldClassifyInlineText() {
        assertTrue(AttachmentService.isInlineText("text/plain; charset=utf-8"));
        assertTrue(AttachmentService.isInlineText("application/json"));
        assertTrue(!AttachmentService.isInlineText("application/pdf"));
        assertTrue(!AttachmentService.isInlineText(null));
    }
}
