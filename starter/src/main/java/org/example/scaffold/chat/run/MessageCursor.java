package org.example.scaffold.chat.run;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 会话历史消息分页游标：{@code {createdAt}:{messageId}}。
 *
 * <p>游标只包含低敏的时间戳与消息标识，不包含消息正文；客户端从响应 {@code nextBefore}
 * 原样回传到下一次请求的 {@code before} 查询参数。
 *
 * @param createdAt 消息创建时间（epoch millis）
 * @param messageId 消息标识
 */
public record MessageCursor(long createdAt, String messageId) {

    private static final Pattern FORMAT = Pattern.compile("^(\\d{1,18}):([^:]+)$");

    /** 规范化构造：校验时间戳与消息标识。 */
    public MessageCursor {
        if (createdAt < 0) {
            throw new IllegalArgumentException("游标 createdAt 不能为负数");
        }
        if (messageId == null || messageId.isBlank()) {
            throw new IllegalArgumentException("游标 messageId 不能为空");
        }
        messageId = messageId.trim();
    }

    /** 格式化为 {@code {createdAt}:{messageId}}。 */
    public String format() {
        return createdAt + ":" + messageId;
    }

    /**
     * 解析客户端传入的游标文本。
     *
     * @param raw 游标字符串，例如 {@code 1700000000000:msg-1}
     * @return 解析后的游标
     * @throws IllegalArgumentException 游标为空或格式非法
     */
    public static MessageCursor parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("历史消息游标不能为空");
        }
        Matcher matcher = FORMAT.matcher(raw.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("历史消息游标格式非法，应为 {createdAt}:{messageId}");
        }
        long createdAt;
        try {
            createdAt = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("历史消息游标时间戳超出范围", e);
        }
        return new MessageCursor(createdAt, matcher.group(2));
    }
}
