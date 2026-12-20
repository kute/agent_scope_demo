package org.example.scaffold.attachment;

import java.util.Optional;

/**
 * 附件元数据存储接口：表 {@code agentscope_attachment} 的读写抽象。
 *
 * <p>字节读写不在此处，统一交给 {@link AttachmentStorage}。
 */
public interface AttachmentStore {

    /**
     * 写入附件元数据。
     *
     * @param record 附件记录
     */
    void insert(AttachmentRecord record);

    /**
     * 按标识查询附件元数据。
     *
     * @param attachmentId 附件标识
     * @return 元数据，不存在时为空
     */
    Optional<AttachmentRecord> findById(String attachmentId);

    /**
     * 删除附件元数据（不存在时静默返回）。
     *
     * @param attachmentId 附件标识
     */
    void delete(String attachmentId);
}
