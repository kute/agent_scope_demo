package org.example.scaffold.chat.event;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kafka 事件坐标：{@code {partition}:{offset}}，同时作为 SSE {@code id} 与续流游标。
 *
 * @param partition 分区号（非负）
 * @param offset    分区内偏移量（非负）
 */
public record EventCoordinate(int partition, long offset) {

    private static final Pattern FORMAT = Pattern.compile("^(\\d{1,9}):(\\d{1,18})$");

    /** 规范化构造：校验分区与偏移量非负。 */
    public EventCoordinate {
        if (partition < 0) {
            throw new IllegalArgumentException("partition 不能为负数");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset 不能为负数");
        }
    }

    /** 格式化为 {@code partition:offset}。 */
    public String format() {
        return partition + ":" + offset;
    }

    /**
     * 解析游标文本。
     *
     * @param raw 游标字符串
     * @return 事件坐标
     * @throws IllegalArgumentException 格式非法
     */
    public static EventCoordinate parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("事件游标不能为空");
        }
        Matcher matcher = FORMAT.matcher(raw.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("事件游标格式非法，应为 {partition}:{offset}");
        }
        try {
            int partition = Integer.parseInt(matcher.group(1));
            long offset = Long.parseLong(matcher.group(2));
            return new EventCoordinate(partition, offset);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("事件游标数值超出范围", e);
        }
    }
}
