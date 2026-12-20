package org.example.scaffold.persistence.message;

import java.util.List;
import java.util.Optional;

/**
 * 会话消息持久化接口：负责密文落库、读取解密与按会话的游标分页。
 *
 * <p>实现约定：
 * <ul>
 *   <li>写入前使用 {@code SensitiveTextCipher} 加密正文，数据库仅保存 {@code ENC1:} 密文；</li>
 *   <li>读取时解密并返回明文模型，解密失败视为存储损坏并抛出运行时异常；</li>
 *   <li>历史分页按 {@code (created_at DESC, message_id DESC)} 倒序，使用 {@code (createdAt, messageId)}
 *       作为游标翻页，游标本身不包含敏感内容。</li>
 * </ul>
 */
public interface ConversationMessageStore {

    /**
     * 保存一条消息（正文加密后入库）。
     *
     * @param message 消息明文模型
     */
    void save(ConversationMessage message);

    /**
     * 按主键查询并解密。
     *
     * @param messageId 消息标识
     * @return 消息，不存在时为空
     */
    Optional<ConversationMessage> findById(String messageId);

    /**
     * 按会话倒序查询历史消息，使用游标翻页。
     *
     * @param sessionId       会话标识
     * @param beforeCreatedAt 游标时间戳；与 {@code beforeMessageId} 同时为空表示查询最新一页
     * @param beforeMessageId 游标消息标识；与 {@code beforeCreatedAt} 同时为空表示查询最新一页
     * @param limit           返回条数上限（1..1000）
     * @return 按创建时间倒序、同时间按消息标识倒序的消息列表
     */
    List<ConversationMessage> listBySession(
            String sessionId, Long beforeCreatedAt, String beforeMessageId, int limit);

    /**
     * 分批删除超过保留窗口的消息。
     *
     * @param cutoff    创建时间截止时间戳（epoch millis，仅删除 {@code created_at < cutoff}）
     * @param batchSize 单批最大删除条数（1..1000）
     * @return 本批实际删除条数
     */
    int deleteOlderThan(long cutoff, int batchSize);
}
