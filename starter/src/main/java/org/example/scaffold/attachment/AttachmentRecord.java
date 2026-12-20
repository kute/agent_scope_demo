package org.example.scaffold.attachment;

import java.util.Objects;

/**
 * 附件元数据持久化模型（表 {@code agentscope_attachment}）。
 *
 * <p>只存元数据与存储定位键，不存字节；字节由 {@link AttachmentStorage} 策略负责。
 *
 * @param attachmentId 附件标识（主键）
 * @param userId       上传用户，用于归属校验
 * @param sessionId    关联会话，可为空（上传时可能尚未创建会话）
 * @param originalName 原始文件名
 * @param mediaType    MIME 类型
 * @param size         字节数
 * @param strategy     存储策略名
 * @param storageKey   策略内部定位键
 * @param createdAt    创建时间（epoch millis）
 */
public record AttachmentRecord(
        String attachmentId,
        String userId,
        String sessionId,
        String originalName,
        String mediaType,
        long size,
        String strategy,
        String storageKey,
        long createdAt) {

    /** 紧凑构造器：校验必填字段。 */
    public AttachmentRecord {
        Objects.requireNonNull(attachmentId, "attachmentId 不能为空");
        Objects.requireNonNull(userId, "userId 不能为空");
        Objects.requireNonNull(originalName, "originalName 不能为空");
        Objects.requireNonNull(mediaType, "mediaType 不能为空");
        Objects.requireNonNull(strategy, "strategy 不能为空");
        Objects.requireNonNull(storageKey, "storageKey 不能为空");
        if (size < 0) {
            throw new IllegalArgumentException("size 不能为负数");
        }
    }

    /** 转换为对外引用。 */
    public AttachmentRef toRef() {
        return new AttachmentRef(
                attachmentId,
                originalName,
                mediaType,
                size,
                AttachmentRef.defaultUrl(attachmentId));
    }

    /** 转换为存储定位信息。 */
    public StoredObject toStoredObject() {
        return new StoredObject(strategy, storageKey, size);
    }

    /** 日志友好字符串：不输出文件名与存储路径。 */
    @Override
    public String toString() {
        return "AttachmentRecord[attachmentId=" + attachmentId
                + ", userId=" + userId
                + ", mediaType=" + mediaType
                + ", size=" + size
                + ", strategy=" + strategy
                + ", createdAt=" + createdAt + "]";
    }
}
