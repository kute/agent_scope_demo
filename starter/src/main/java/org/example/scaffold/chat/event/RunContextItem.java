package org.example.scaffold.chat.event;

/**
 * 上下文注入事件中的单条消息摘要（对应运行时 {@code AgentContextItem}）。
 *
 * @param role   消息角色（system / user / assistant / tool 等）
 * @param text   文本预览，超长时由采集侧截断
 * @param latest 是否为本轮最新输入；false 表示历史消息或系统注入
 */
public record RunContextItem(String role, String text, boolean latest) {
}
