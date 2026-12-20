package org.example.scaffold.runtime.contract;

/**
 * 一次模型调用前注入的单条上下文消息摘要。
 *
 * <p>用于在聊天页展示「提示词注入 / 历史消息注入」过程：只保留角色与文本预览，
 * 不携带 SDK 消息对象，避免把 SDK 内部结构泄漏到上层与事件日志。
 *
 * @param role   消息角色，取值来自 SDK 的 {@code MsgRole}（system / user / assistant / tool 等）
 * @param text   文本预览，超长时由采集侧截断
 * @param latest 是否为本轮最新一条用户输入（false 表示历史消息或系统注入）
 */
public record AgentContextItem(String role, String text, boolean latest) {
}
