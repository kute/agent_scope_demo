package org.example.scaffold.longterm;

import reactor.core.publisher.Mono;

/**
 * 应用层长期记忆存储 SPI：按用户隔离，负责检索与记录对话。
 */
public interface LongTermMemoryStore {

    /**
     * 按查询文本检索该用户的长期记忆。
     *
     * @param query 查询文本
     * @return 记忆文本，空结果返回空串
     */
    Mono<String> retrieve(String query);

    /**
     * 记录一轮用户与助手对话。
     *
     * @param userText       用户输入
     * @param assistantReply 助手回复
     * @return 记录完成信号
     */
    Mono<Void> record(String userText, String assistantReply);
}
