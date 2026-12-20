package org.example.scaffold.controller.admin.dto;

import java.util.List;

/**
 * Agent 运行时配置更新请求；字段为 {@code null} 表示不改动对应覆盖项。
 *
 * @param systemPrompt      系统提示词；空字符串表示删除覆盖并回退默认值
 * @param compactionEnabled 是否启用压缩
 * @param triggerMessages   压缩触发消息数
 * @param keepMessages      压缩保留消息数
 * @param disabledTools     需要禁用的工具名称
 * @param disabledSkills    需要禁用的技能名称
 */
public record AdminAgentConfigRequest(
        String systemPrompt,
        Boolean compactionEnabled,
        Integer triggerMessages,
        Integer keepMessages,
        List<String> disabledTools,
        List<String> disabledSkills) {
}
