package org.example.scaffold.attachment;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.AttachmentProperties;

/**
 * 附件业务服务：上传校验、归属校验、字节解析与删除。
 *
 * <p>职责边界：
 * <ul>
 *   <li>字节落地交给 {@link AttachmentStorage}（策略可替换），元数据交给 {@link AttachmentStore}；</li>
 *   <li>所有对外方法都要求 {@code userId}，并按「不属于本人即视为不存在」处理，避免资源枚举；</li>
 *   <li>日志只输出附件标识、类型、大小等低敏信息，不输出文件名与内容。</li>
 * </ul>
 */
@Slf4j
public class AttachmentService {

    /** 仅发送附件、无文本时写入消息正文的占位文案（消息正文不允许为空串）。 */
    public static final String PLACEHOLDER_TEXT = "（附件）";

    /**
     * 文本类附件内联进模型输入时的截断上限（实例便捷方法）。
     *
     * @return 最大字符数
     */
    public int inlineTextMaxChars() {
        return inlineTextMaxChars(properties);
    }

    /** 原始文件名最大长度。 */
    private static final int MAX_NAME_LENGTH = 200;

    private final AttachmentProperties properties;
    private final AttachmentStorage storage;
    private final AttachmentStore store;
    private final Clock clock;

    /**
     * 创建附件服务。
     *
     * @param properties 附件配置
     * @param storage    已选中的存储策略
     * @param store      元数据存储
     */
    public AttachmentService(AttachmentProperties properties, AttachmentStorage storage, AttachmentStore store) {
        this(properties, storage, store, Clock.systemUTC());
    }

    /**
     * 创建附件服务（可注入时钟，便于测试）。
     *
     * @param properties 附件配置
     * @param storage    已选中的存储策略
     * @param store      元数据存储
     * @param clock      时钟
     */
    public AttachmentService(
            AttachmentProperties properties, AttachmentStorage storage, AttachmentStore store, Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties 不能为空");
        this.storage = Objects.requireNonNull(storage, "storage 不能为空");
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /** 是否启用附件能力。 */
    public boolean isEnabled() {
        return properties.isEnabled();
    }

    /** 当前存储策略名。 */
    public String strategy() {
        return storage.strategy();
    }

    /**
     * 上传附件：校验 → 落盘 → 写元数据。
     *
     * @param userId       上传用户
     * @param sessionId    关联会话，可为空
     * @param originalName 原始文件名
     * @param mediaType    MIME 类型，可为空（为空时按二进制处理）
     * @param data         附件字节
     * @return 附件引用
     * @throws IllegalArgumentException 未启用、内容为空、超过大小上限
     */
    public AttachmentRef upload(
            String userId, String sessionId, String originalName, String mediaType, byte[] data) {
        requireEnabled();
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("附件内容为空");
        }
        long maxBytes = properties.maxFileSizeBytes();
        if (data.length > maxBytes) {
            throw new IllegalArgumentException(
                    "附件大小超过上限 " + (maxBytes / 1024 / 1024) + " MB");
        }
        String safeName = sanitizeName(originalName);
        String safeType = normalizeMediaType(mediaType);
        String attachmentId = UUID.randomUUID().toString();
        StoredObject stored = storage.store(attachmentId, safeName, safeType, data);
        AttachmentRecord record = new AttachmentRecord(
                attachmentId,
                userId,
                sessionId == null || sessionId.isBlank() ? null : sessionId,
                safeName,
                safeType,
                data.length,
                stored.strategy(),
                stored.key(),
                clock.millis());
        try {
            store.insert(record);
        } catch (RuntimeException e) {
            // 元数据落库失败时回收已写入的字节，避免产生孤儿文件。
            storage.delete(stored);
            throw e;
        }
        log.info("[attachment] 上传成功：id={}，userId={}，mediaType={}，size={}，strategy={}",
                attachmentId, userId, safeType, data.length, stored.strategy());
        return record.toRef();
    }

    /**
     * 校验一组附件标识：去重、数量上限、存在性与归属。
     *
     * @param userId 当前用户
     * @param ids    附件标识列表，可为空
     * @return 附件引用（保持入参顺序）
     * @throws IllegalArgumentException 数量超限、附件不存在或不属于当前用户
     */
    public List<AttachmentRef> requireOwned(String userId, List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        requireEnabled();
        Set<String> unique = new LinkedHashSet<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                unique.add(id.trim());
            }
        }
        int max = Math.max(1, properties.getMaxFilesPerMessage());
        if (unique.size() > max) {
            throw new IllegalArgumentException("单条消息最多携带 " + max + " 个附件");
        }
        List<AttachmentRef> refs = new ArrayList<>(unique.size());
        for (String id : unique) {
            refs.add(requireOwned(userId, id).toRef());
        }
        return List.copyOf(refs);
    }

    /**
     * 解析附件字节（供 run 组装多模态输入使用）。
     *
     * @param userId 当前用户
     * @param ids    附件标识列表
     * @return 附件引用与字节
     */
    public List<ResolvedAttachment> resolve(String userId, List<String> ids) {
        List<AttachmentRef> refs = requireOwned(userId, ids);
        List<ResolvedAttachment> resolved = new ArrayList<>(refs.size());
        for (AttachmentRef ref : refs) {
            resolved.add(load(userId, ref.id()));
        }
        return List.copyOf(resolved);
    }

    /**
     * 读取单个附件（含字节），用于预览与下载。
     *
     * @param userId 当前用户
     * @param id     附件标识
     * @return 附件引用与字节
     * @throws IllegalArgumentException 附件不存在或不属于当前用户
     */
    public ResolvedAttachment load(String userId, String id) {
        AttachmentRecord record = requireOwned(userId, id);
        byte[] data = storage.load(record.toStoredObject());
        return new ResolvedAttachment(record.toRef(), data);
    }

    /**
     * 读取附件元数据（不含字节）。
     *
     * @param userId 当前用户
     * @param id     附件标识
     * @return 元数据
     * @throws IllegalArgumentException 附件不存在或不属于当前用户
     */
    public AttachmentRecord requireOwned(String userId, String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("附件标识不能为空");
        }
        Optional<AttachmentRecord> record = store.findById(id.trim());
        if (record.isEmpty() || !record.get().userId().equals(userId)) {
            throw new IllegalArgumentException("附件不存在或无权访问：" + id);
        }
        return record.get();
    }

    /**
     * 删除附件（字节 + 元数据）。
     *
     * @param userId 当前用户
     * @param id     附件标识
     */
    public void delete(String userId, String id) {
        AttachmentRecord record = requireOwned(userId, id);
        storage.delete(record.toStoredObject());
        store.delete(record.attachmentId());
        log.info("[attachment] 已删除附件：id={}，userId={}", record.attachmentId(), userId);
    }

    /**
     * 判断附件是否为可内联文本（纯文本、Markdown、JSON、CSV、XML、YAML 等）。
     *
     * @param mediaType MIME 类型
     * @return 是否可按文本内联
     */
    public static boolean isInlineText(String mediaType) {
        if (mediaType == null) {
            return false;
        }
        String type = mediaType.trim().toLowerCase(Locale.ROOT);
        int semicolon = type.indexOf(';');
        if (semicolon > 0) {
            type = type.substring(0, semicolon).trim();
        }
        if (type.startsWith("text/")) {
            return true;
        }
        return Set.of(
                        "application/json",
                        "application/xml",
                        "application/yaml",
                        "application/x-yaml",
                        "application/javascript",
                        "application/sql")
                .contains(type);
    }

    /**
     * 文本类附件内联进模型输入时的截断上限。
     *
     * @param properties 附件配置
     * @return 最大字符数
     */
    public static int inlineTextMaxChars(AttachmentProperties properties) {
        return Math.max(1000, properties.getInlineTextMaxChars());
    }

    /** 去掉路径片段并限制长度的文件名。 */
    private static String sanitizeName(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            return "未命名附件";
        }
        String name = originalName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.trim();
        if (name.isEmpty()) {
            return "未命名附件";
        }
        return name.length() > MAX_NAME_LENGTH ? name.substring(0, MAX_NAME_LENGTH) : name;
    }

    /** 规范化 MIME 类型：去掉参数、截断长度。 */
    private static String normalizeMediaType(String mediaType) {
        if (mediaType == null || mediaType.isBlank()) {
            return "application/octet-stream";
        }
        String type = mediaType.trim().toLowerCase(Locale.ROOT);
        int semicolon = type.indexOf(';');
        if (semicolon > 0) {
            type = type.substring(0, semicolon).trim();
        }
        if (type.isEmpty() || type.length() > 128) {
            return "application/octet-stream";
        }
        return type;
    }

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new IllegalArgumentException("附件功能未启用（demo.attachment.enabled=false）");
        }
    }

    /**
     * 已解析的附件：引用 + 字节。
     *
     * @param ref  附件引用
     * @param data 附件字节
     */
    public record ResolvedAttachment(AttachmentRef ref, byte[] data) {

        /** 紧凑构造器：校验必填字段。 */
        public ResolvedAttachment {
            Objects.requireNonNull(ref, "ref 不能为空");
            Objects.requireNonNull(data, "data 不能为空");
        }

        /** 按 UTF-8 解码为文本（仅文本类附件使用）。 */
        public String asText() {
            return new String(data, StandardCharsets.UTF_8);
        }
    }
}
