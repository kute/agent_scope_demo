package org.example.scaffold.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 本地存储策略测试：落盘路径、扩展名清洗、路径穿越防护与删除。
 */
class LocalFileAttachmentStorageTest {

    @Test
    void shouldStoreLoadAndDelete(@TempDir Path dir) throws IOException {
        LocalFileAttachmentStorage storage = new LocalFileAttachmentStorage(dir.toString());
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);

        StoredObject stored = storage.store("att-12345678", "note.TXT", "text/plain", data);

        assertEquals(LocalFileAttachmentStorage.STRATEGY, stored.strategy());
        assertEquals(data.length, stored.size());
        assertTrue(stored.key().endsWith("/att-12345678.txt"), "扩展名应被规范为小写：" + stored.key());
        Path file = dir.resolve(stored.key());
        assertTrue(Files.isRegularFile(file), "文件应已落盘：" + file);
        assertEquals("hello", new String(storage.load(stored), StandardCharsets.UTF_8));

        storage.delete(stored);
        assertThrows(NoSuchElementException.class, () -> storage.load(stored));
    }

    @Test
    void shouldFallBackToMediaTypeExtension(@TempDir Path dir) {
        LocalFileAttachmentStorage storage = new LocalFileAttachmentStorage(dir.toString());

        StoredObject stored = storage.store("att-87654321", "无扩展名", "image/png", new byte[] {1, 2});

        assertTrue(stored.key().endsWith(".png"), "无扩展名时应回退 MIME 映射：" + stored.key());
    }

    @Test
    void shouldDropUnsafeExtension(@TempDir Path dir) {
        LocalFileAttachmentStorage storage = new LocalFileAttachmentStorage(dir.toString());

        StoredObject stored = storage.store("att-abcdef12", "evil.../../x", "application/octet-stream", new byte[] {1});

        assertTrue(stored.key().endsWith("/att-abcdef12"), "非法扩展名应被丢弃：" + stored.key());
    }

    @Test
    void shouldRejectPathTraversal(@TempDir Path dir) {
        LocalFileAttachmentStorage storage = new LocalFileAttachmentStorage(dir.toString());
        StoredObject escaped = new StoredObject(LocalFileAttachmentStorage.STRATEGY, "../outside.txt", 1);

        assertThrows(IllegalArgumentException.class, () -> storage.load(escaped));
        assertThrows(IllegalArgumentException.class, () -> storage.delete(escaped));
    }

    @Test
    void shouldRejectForeignStrategyAndUnsafeId(@TempDir Path dir) {
        LocalFileAttachmentStorage storage = new LocalFileAttachmentStorage(dir.toString());

        assertThrows(
                IllegalArgumentException.class,
                () -> storage.load(new StoredObject("oss", "2026-01-01/x.png", 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> storage.store("../evil", "x.png", "image/png", new byte[] {1}));
    }
}
