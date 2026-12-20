package org.example.scaffold.controller.admin.dto;

import java.util.List;

/**
 * Agent 运行时配置视图：系统提示词、压缩策略、工具与技能启停。
 *
 * @param systemPrompt        当前生效的系统提示词（覆盖值优先）
 * @param defaultSystemPrompt 配置文件中的默认系统提示词
 * @param systemPromptOverridden 是否存在管理页覆盖
 * @param compactionEnabled   是否启用压缩
 * @param triggerMessages     压缩触发消息数
 * @param keepMessages        压缩保留消息数
 * @param tools               工具清单
 * @param skills              技能清单
 */
public record AdminAgentConfigResponse(
        String systemPrompt,
        String defaultSystemPrompt,
        boolean systemPromptOverridden,
        boolean compactionEnabled,
        int triggerMessages,
        int keepMessages,
        List<Item> tools,
        List<Item> skills) {

    /**
     * 注册表条目。
     *
     * @param name        名称
     * @param description 描述
     * @param enabled     是否启用
     */
    public record Item(String name, String description, boolean enabled) {
    }
}
