package org.example.scaffold.runtime.contract;

import java.util.Map;

/**
 * 结构化输出执行结果：屏蔽 SDK 的 Msg 结构，只暴露调用方需要的稳定字段。
 *
 * @param runId          本次执行标识
 * @param replyId        模型回复消息标识
 * @param structuredData 解析后的结构化数据（对应请求传入的 JSON Schema）
 */
public record AgentStructuredResult(
        String runId, String replyId, Map<String, Object> structuredData) {
}
