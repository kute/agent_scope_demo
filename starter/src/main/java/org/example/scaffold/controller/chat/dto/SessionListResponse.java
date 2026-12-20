package org.example.scaffold.controller.chat.dto;

import java.util.List;

/**
 * 会话列表响应体：{@code {items, hasMore}}。
 *
 * @param items   当前页会话（按最近活跃时间倒序）
 * @param hasMore 是否还有更早的会话；为 {@code true} 时可用更大的 {@code offset} 继续翻页
 */
public record SessionListResponse(List<SessionSummaryResponse> items, boolean hasMore) {
}
