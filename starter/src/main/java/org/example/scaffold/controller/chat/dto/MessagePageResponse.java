package org.example.scaffold.controller.chat.dto;

import java.util.List;

/**
 * 历史消息分页响应体：{@code {items, nextBefore}}。
 *
 * @param items      当前页消息（按创建时间倒序）
 * @param nextBefore 下一页游标；没有更早消息时为 {@code null}
 */
public record MessagePageResponse(List<MessageItemResponse> items, String nextBefore) {
}
