package org.example.scaffold.attachment;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.GetObjectRequest;
import com.aliyun.oss.model.ObjectMetadata;
import com.aliyun.oss.model.PutObjectRequest;
import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.AttachmentProperties;

/**
 * 阿里云 OSS 附件存储策略：把附件字节写入指定 Bucket，元数据仍保存在本地数据库表。
 *
 * <p>对象 key 规则 {@code {prefix}/{yyyy-MM-dd}/{attachmentId}{ext}}；文件名只使用服务端生成的
 * 附件标识，扩展名按白名单清洗。客户端随容器关闭释放，凭据只从配置/环境变量注入。
 */
@Slf4j
public class OssAttachmentStorage implements AttachmentStorage, AutoCloseable {

    /** 策略名。 */
    public static final String STRATEGY = "oss";

    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private static final Pattern SAFE_EXT = Pattern.compile("^[A-Za-z0-9]{1,10}$");
    private static final Map<String, String> MEDIA_TYPE_EXT = Map.ofEntries(
            Map.entry("image/png", "png"),
            Map.entry("image/jpeg", "jpg"),
            Map.entry("image/jpg", "jpg"),
            Map.entry("image/gif", "gif"),
            Map.entry("image/webp", "webp"),
            Map.entry("image/bmp", "bmp"),
            Map.entry("audio/mpeg", "mp3"),
            Map.entry("audio/wav", "wav"),
            Map.entry("audio/ogg", "ogg"),
            Map.entry("video/mp4", "mp4"),
            Map.entry("text/plain", "txt"),
            Map.entry("text/markdown", "md"),
            Map.entry("text/csv", "csv"),
            Map.entry("application/json", "json"),
            Map.entry("application/pdf", "pdf"));

    private final OSS client;
    private final String bucket;
    private final String prefix;

    /**
     * 创建 OSS 附件存储策略。
     *
     * @param properties 附件配置（读取 {@code demo.attachment.oss.*}）
     */
    public OssAttachmentStorage(AttachmentProperties properties) {
        AttachmentProperties.Oss oss = properties.getOss();
        if (oss == null || isBlank(oss.getEndpoint()) || isBlank(oss.getBucket())) {
            throw new IllegalStateException(
                    "启用 OSS 附件存储需要配置 demo.attachment.oss.endpoint 与 bucket");
        }
        if (isBlank(oss.getAccessKeyId()) || isBlank(oss.getAccessKeySecret())) {
            throw new IllegalStateException(
                    "启用 OSS 附件存储需要配置 demo.attachment.oss.access-key-id / access-key-secret");
        }
        this.bucket = oss.getBucket().trim();
        this.prefix = normalizePrefix(oss.getPrefix());
        this.client = OSSClientBuilder.create()
                .endpoint(oss.getEndpoint().trim())
                .credentialsProvider(new com.aliyun.oss.common.auth.DefaultCredentialProvider(
                        oss.getAccessKeyId().trim(),
                        oss.getAccessKeySecret().trim(),
                        oss.getSecurityToken() == null ? null : oss.getSecurityToken().trim()))
                .build();
        log.info("[attachment] OSS 存储策略就绪：strategy={}，bucket={}，prefix={}",
                STRATEGY, bucket, prefix);
    }

    @Override
    public String strategy() {
        return STRATEGY;
    }

    @Override
    public StoredObject store(String attachmentId, String originalName, String mediaType, byte[] data) {
        Objects.requireNonNull(data, "data 不能为空");
        requireSafeId(attachmentId);
        String ext = resolveExtension(originalName, mediaType);
        String key = resolveKey(prefix + "/" + datePart() + "/" + attachmentId
                + (ext.isEmpty() ? "" : "." + ext));
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(data.length);
        if (!isBlank(mediaType)) {
            metadata.setContentType(mediaType);
        }
        try {
            client.putObject(new PutObjectRequest(
                    bucket, key, new ByteArrayInputStream(data), metadata));
        } catch (RuntimeException e) {
            throw new IllegalStateException("上传附件到 OSS 失败：" + attachmentId, e);
        }
        return new StoredObject(STRATEGY, key, data.length);
    }

    @Override
    public byte[] load(StoredObject object) {
        String key = resolveObjectKey(object);
        try (com.aliyun.oss.model.OSSObject ossObject =
                client.getObject(new GetObjectRequest(bucket, key))) {
            return ossObject.getObjectContent().readAllBytes();
        } catch (com.aliyun.oss.OSSException e) {
            if ("NoSuchKey".equals(e.getErrorCode())) {
                throw new NoSuchElementException("附件内容不存在：" + object.key());
            }
            throw new IllegalStateException("读取 OSS 附件失败：" + object.key(), e);
        } catch (Exception e) {
            throw new IllegalStateException("读取 OSS 附件失败：" + object.key(), e);
        }
    }

    @Override
    public void delete(StoredObject object) {
        try {
            client.deleteObject(bucket, resolveObjectKey(object));
        } catch (RuntimeException e) {
            log.warn("[attachment] 删除 OSS 附件失败：key={}，error={}",
                    object.key(), e.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        try {
            client.shutdown();
        } catch (RuntimeException e) {
            log.warn("[attachment] 关闭 OSS 客户端异常：error={}", e.getClass().getSimpleName());
        }
    }

    private String resolveObjectKey(StoredObject object) {
        Objects.requireNonNull(object, "object 不能为空");
        if (!STRATEGY.equals(object.strategy())) {
            throw new IllegalArgumentException("存储策略不匹配：" + object.strategy());
        }
        if (isBlank(object.key()) || object.key().startsWith("/") || object.key().contains("..")) {
            throw new IllegalArgumentException("非法的存储 key：" + object.key());
        }
        return object.key();
    }

    private static void requireSafeId(String attachmentId) {
        if (attachmentId == null || !SAFE_ID.matcher(attachmentId).matches()) {
            throw new IllegalArgumentException("非法的附件标识：" + attachmentId);
        }
    }

    private static String resolveKey(String raw) {
        String key = raw.replaceAll("/+", "/");
        if (key.startsWith("/")) {
            key = key.substring(1);
        }
        return key;
    }

    private static String datePart() {
        return LocalDate.now(ZoneId.systemDefault()).toString();
    }

    private static String normalizePrefix(String raw) {
        if (raw == null || raw.isBlank()) {
            return "attachments";
        }
        String normalized = raw.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isEmpty() ? "attachments" : normalized;
    }

    private static String resolveExtension(String originalName, String mediaType) {
        if (originalName != null) {
            int dot = originalName.lastIndexOf('.');
            if (dot >= 0 && dot < originalName.length() - 1) {
                String candidate = originalName.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (SAFE_EXT.matcher(candidate).matches()) {
                    return candidate;
                }
            }
        }
        if (mediaType != null) {
            String byType = MEDIA_TYPE_EXT.get(mediaType.toLowerCase(Locale.ROOT));
            if (byType != null) {
                return byType;
            }
        }
        return "";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
