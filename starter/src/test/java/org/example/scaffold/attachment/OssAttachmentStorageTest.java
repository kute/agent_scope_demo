package org.example.scaffold.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.example.scaffold.properties.AttachmentProperties;
import org.junit.jupiter.api.Test;

/** OSS 附件存储测试：配置校验与非法附件标识拦截。 */
class OssAttachmentStorageTest {

    @Test
    void shouldValidateRequiredOssConfiguration() {
        AttachmentProperties missingEndpoint = new AttachmentProperties();
        missingEndpoint.setStorage("oss");
        assertThrows(IllegalStateException.class, () -> new OssAttachmentStorage(missingEndpoint));

        AttachmentProperties missingKeys = new AttachmentProperties();
        missingKeys.setStorage("oss");
        missingKeys.getOss().setEndpoint("http://localhost:9000");
        missingKeys.getOss().setBucket("demo-bucket");
        assertThrows(IllegalStateException.class, () -> new OssAttachmentStorage(missingKeys));
    }

    @Test
    void shouldRejectUnsafeAttachmentIdBeforeUpload() {
        AttachmentProperties properties = new AttachmentProperties();
        properties.setStorage("oss");
        properties.getOss().setEndpoint("http://localhost:9000");
        properties.getOss().setBucket("demo-bucket");
        properties.getOss().setAccessKeyId("ak");
        properties.getOss().setAccessKeySecret("sk");
        try (OssAttachmentStorage storage = new OssAttachmentStorage(properties)) {
            assertEquals("oss", storage.strategy());
            assertThrows(IllegalArgumentException.class,
                    () -> storage.store("../bad", "a.txt", "text/plain", new byte[]{1}));
        }
    }
}
