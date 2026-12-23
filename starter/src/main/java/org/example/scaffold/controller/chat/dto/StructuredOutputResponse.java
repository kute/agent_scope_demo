package org.example.scaffold.controller.chat.dto;

import java.util.Map;
import org.example.scaffold.runtime.contract.AgentStructuredResult;

/**
 * 结构化输出响应体。
 *
 * @param runId 执行标识
 * @param replyId 回复标识
 * @param data 解析后的结构化数据
 */
public record StructuredOutputResponse(
        String runId, String replyId, Map<String, Object> data) {

    /** 从运行时结果转换。 */
    public static StructuredOutputResponse from(AgentStructuredResult result) {
        return new StructuredOutputResponse(
                result.runId(), result.replyId(), result.structuredData());
    }
}
