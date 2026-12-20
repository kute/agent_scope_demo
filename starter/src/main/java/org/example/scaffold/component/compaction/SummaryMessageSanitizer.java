package org.example.scaffold.component.compaction;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 摘要消息清洗器：从压缩结果中提取纯摘要文本，处理固定前缀与空摘要。
 *
 * <p>规则：
 * <ul>
 *   <li>若文本包含 {@code <summary>...</summary>}，只保留最后一个闭合标签内的内容；</li>
 *   <li>去除常见固定前缀（如“摘要：”“Summary:”）与代码块围栏；</li>
 *   <li>折叠多余空白；空文本返回空字符串，由调用方决定回退上一份摘要；</li>
 *   <li>超出最大长度时截断并追加省略号。</li>
 * </ul>
 *
 * <p>本类无状态，可安全复用。
 */
public final class SummaryMessageSanitizer {

    private static final Pattern SUMMARY_TAG =
            Pattern.compile("(?is)<summary\\b[^>]*>(.*?)</summary>");
    private static final Pattern CODE_FENCE = Pattern.compile("(?s)^```[a-zA-Z0-9_-]*\\s*|\\s*```$");
    private static final String[] FIXED_PREFIXES = {"摘要：", "摘要:", "总结：", "总结:", "Summary:", "summary:"};

    private SummaryMessageSanitizer() {
    }

    /**
     * 提取并清洗摘要文本（不限长）。
     *
     * @param raw 原始摘要文本，可为空
     * @return 清洗后的摘要；空摘要返回空字符串
     */
    public static String extract(String raw) {
        return sanitize(raw, 0);
    }

    /**
     * 提取并清洗摘要文本，并按最大字符数截断。
     *
     * @param raw       原始摘要文本，可为空
     * @param maxLength 最大字符数，0 或负数表示不截断
     * @return 清洗后的摘要；空摘要返回空字符串
     */
    public static String sanitize(String raw, int maxLength) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw;
        Matcher matcher = SUMMARY_TAG.matcher(text);
        String tagged = null;
        // 取最后一个 <summary> 块，避免提示词模板中的示例标签干扰。
        while (matcher.find()) {
            tagged = matcher.group(1);
        }
        if (tagged != null) {
            text = tagged;
        }
        text = text.trim();
        text = CODE_FENCE.matcher(text).replaceAll("").trim();
        text = stripFixedPrefix(text);
        // 折叠换行与连续空白，避免摘要中出现不可控的大段空白。
        text = text.replace('\r', '\n').replaceAll("[\\t ]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
        if (text.isEmpty()) {
            return "";
        }
        return truncate(text, maxLength);
    }

    /**
     * 解析最终应保留的摘要：当前摘要为空时回退到上一份摘要，并对结果限长。
     *
     * @param current   本次压缩产出的摘要，可为空
     * @param previous  上一份有效摘要，可为空
     * @param maxLength 最大字符数，0 或负数表示不截断
     * @return 最终保留的摘要文本
     */
    public static String resolve(String current, String previous, int maxLength) {
        String cleaned = sanitize(current, maxLength);
        if (!cleaned.isEmpty()) {
            return cleaned;
        }
        return sanitize(previous, maxLength);
    }

    /** 判断摘要是否为空（null、空白或仅含固定前缀/标签）。 */
    public static boolean isEmpty(String raw) {
        return extract(raw).isEmpty();
    }

    private static String stripFixedPrefix(String text) {
        String result = text;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String prefix : FIXED_PREFIXES) {
                if (result.startsWith(prefix)) {
                    result = result.substring(prefix.length()).trim();
                    changed = true;
                }
            }
        }
        return result;
    }

    private static String truncate(String text, int maxLength) {
        if (maxLength <= 0 || text.length() <= maxLength) {
            return text;
        }
        int end = Math.max(0, maxLength - 3);
        // 避免截断到代理对中间。
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end).trim() + "...";
    }

    /** 规范化比较用摘要（大小写不敏感地去除首尾空白），用于判断摘要是否变化。 */
    public static String normalizeForCompare(String raw) {
        String cleaned = extract(raw);
        return cleaned.isEmpty() ? "" : cleaned.toLowerCase(Locale.ROOT);
    }
}
