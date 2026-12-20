package org.example.scaffold.persistence.session;

import java.util.List;

/**
 * 会话持久化接口：会话列表聚合查询与按会话删除。
 *
 * <p>会话没有独立表，由 {@code agent_run.session_id} 隐式构成，因此本接口只提供
 * 「按用户列出会话」与「按会话清理 run 与消息」两类操作，不负责会话创建
 * （会话在首次创建 run 时自然产生）。
 *
 * <p>实现约定：
 * <ul>
 *   <li>标题取会话内最早一条用户消息，读取时解密为明文，日志与异常不输出正文；</li>
 *   <li>删除只清理归属该用户的终态 run 与全部消息，活跃 run 由业务层先行拦截。</li>
 * </ul>
 */
public interface ChatSessionStore {

    /**
     * 按用户列出会话，按最近活跃时间倒序。
     *
     * @param userId 用户标识
     * @param limit  返回条数上限（1..200）
     * @param offset 偏移量（≥0）
     * @return 会话列表，按最近活跃时间倒序
     */
    List<ChatSessionRecord> listByUser(String userId, int limit, long offset);

    /**
     * 删除会话下归属该用户的终态 run 与全部消息。
     *
     * @param sessionId 会话标识
     * @param userId    用户标识
     */
    void deleteBySessionAndUser(String sessionId, String userId);
}
