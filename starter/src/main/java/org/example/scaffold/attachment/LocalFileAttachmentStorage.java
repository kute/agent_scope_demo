package org.example.scaffold.attachment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

/**
 * 本地文件系统存储策略：按固定目录 {@code {baseDir}/{yyyy-MM-dd}/{attachmentId}{ext}} 落盘。
 *
 * <p>安全约定：
 * <ul>
 *   <li>文件名只使用服务端生成的 {@code attachmentId}，原始文件名仅用于推断扩展名，避免路径穿越；</li>
 *   <li>扩展名做白名单清洗（非字母数字一律丢弃，最长 10 位），杜绝 {@code . . /} 之类注入；</li>
 *   <li>读写前统一 {@code normalize()} 并校验结果仍位于根目录内，越界直接拒绝；</li>
 *   <li>根目录在构造时创建，缺失目录自动补齐。</li>
 * </ul>
 */
@Slf4j
public class LocalFileAttachmentStorage implements AttachmentStorage {

    /** 策略名。 */
    public static final String STRATEGY = "local";

    /** 附件标识允许的字符（UUID 与兼容标识）。 */
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");

    /** 扩展名清洗：仅保留字母数字，最长 10 位。 */
    private static final Pattern SAFE_EXT = Pattern.compile("^[A-Za-z0-9]{1,10}$");

    /** 常见 MIME 到扩展名的兜底映射（原始文件名无扩展名时使用）。 */
    private static final Map<String, String> MEDIA_TYPE_EXT = Map.ofEntries(
            Map.entry("image/png", "png"),
            Map.entry("image/jpeg", "jpg"),
            Map.entry("image/jpg", "jpg"),
            Map.entry("image/gif", "gif"),
            Map.entry("image/webp", "webp"),
            Map.entry("image/bmp", "bmp"),
            Map.entry("image/svg+xml", "svg"),
            Map.entry("text/plain", "txt"),
            Map.entry("text/markdown", "md"),
            Map.entry("text/csv", "csv"),
            Map.entry("application/json", "json"),
            Map.entry("application/pdf", "pdf"));

    private final Path baseDir;

    /**
     * 创建本地存储策略。
     *
     * @param localDir 本地根目录（相对路径按进程工作目录解析）
     */
    public LocalFileAttachmentStorage(String localDir) {
        String dir = localDir == null || localDir.isBlank() ? ".agentscope/uploads" : localDir.trim();
        this.baseDir = Paths.get(dir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.baseDir);
        } catch (IOException e) {
            throw new IllegalStateException("初始化附件本地目录失败：" + this.baseDir, e);
        }
        log.info("[attachment] 本地存储策略就绪：strategy={}，baseDir={}", STRATEGY, this.baseDir);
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
        String key = LocalDate.now(ZoneId.systemDefault()) + "/" + attachmentId + (ext.isEmpty() ? "" : "." + ext);
        Path target = resolveInsideBase(key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, data, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("写入附件失败：" + attachmentId, e);
        }
        return new StoredObject(STRATEGY, key, data.length);
    }

    @Override
    public byte[] load(StoredObject object) {
        Path target = resolveKey(object);
        if (!Files.isRegularFile(target)) {
            throw new NoSuchElementException("附件内容不存在：" + object.key());
        }
        try {
            return Files.readAllBytes(target);
        } catch (IOException e) {
            throw new IllegalStateException("读取附件失败：" + object.key(), e);
        }
    }

    @Override
    public void delete(StoredObject object) {
        Path target = resolveKey(object);
        try {
            Files.deleteIfExists(target);
        } catch (IOException e) {
            log.warn("[attachment] 删除附件失败：key={}，error={}", object.key(), e.getClass().getSimpleName());
        }
    }

    /** 校验存储定位信息属于本策略，并解析为根目录内的安全路径。 */
    private Path resolveKey(StoredObject object) {
        Objects.requireNonNull(object, "object 不能为空");
        if (!STRATEGY.equals(object.strategy())) {
            throw new IllegalArgumentException("存储策略不匹配：" + object.strategy());
        }
        return resolveInsideBase(object.key());
    }

    /** 解析 key 并保证结果仍位于根目录内（防路径穿越）。 */
    private Path resolveInsideBase(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("存储 key 不能为空");
        }
        Path target = baseDir.resolve(key).normalize();
        if (!target.startsWith(baseDir)) {
            throw new IllegalArgumentException("非法的存储 key：" + key);
        }
        return target;
    }

    /** 附件标识必须为受控字符集，避免被当作路径片段。 */
    private static void requireSafeId(String attachmentId) {
        if (attachmentId == null || !SAFE_ID.matcher(attachmentId).matches()) {
            throw new IllegalArgumentException("非法的附件标识：" + attachmentId);
        }
    }

    /** 推断扩展名：优先原始文件名，其次 MIME 映射，均不可用时返回空串。 */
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
            String normalized = mediaType.trim().toLowerCase(Locale.ROOT);
            int semicolon = normalized.indexOf(';');
            if (semicolon > 0) {
                normalized = normalized.substring(0, semicolon).trim();
            }
            String mapped = MEDIA_TYPE_EXT.get(normalized);
            if (mapped != null) {
                return mapped;
            }
        }
        return "";
    }
}
