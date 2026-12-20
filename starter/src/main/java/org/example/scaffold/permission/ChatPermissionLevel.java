package org.example.scaffold.permission;

import java.util.Locale;
import java.util.Optional;

/**
 * 聊天页的权限档位：控制「工具调用是否需要人工确认」。
 *
 * <p>三档是对 AgentScope 权限系统（{@code PermissionMode} + ALLOW / ASK / DENY 规则 + 工具内置检查）
 * 的一层用户语义封装。关键约束来自 SDK 的判定顺序：
 * <b>DENY 规则 → ASK 规则 → 工具内置检查 → ALLOW 规则 → BYPASS 兜底 → 默认 ASK</b>，
 * 因此「不再询问」不能只切模式，还必须移除会话里的 ASK 规则（ASK 规则优先于模式）。
 *
 * <ul>
 *   <li>{@link #ASK}：默认询问。命中 ASK 规则或未命中任何规则的工具调用会暂停，等待用户确认；</li>
 *   <li>{@link #AUTO}：无需询问。不再暂停询问，但保留 DENY 规则与工具内置安全检查；</li>
 *   <li>{@link #FULL}：完全访问。放行全部工具调用（含 DENY 规则）；仅工具内置安全检查不可绕过。</li>
 * </ul>
 */
public enum ChatPermissionLevel {

    /** 默认询问：ASK 规则生效，未命中规则的调用也会询问。 */
    ASK("ask", "默认询问", "高风险工具调用会暂停，等你确认后再执行"),

    /** 无需询问：不再暂停询问，禁止规则与工具内置安全检查仍然生效。 */
    AUTO("auto", "无需询问", "工具调用不再暂停询问；禁止规则与工具内置安全检查仍然生效"),

    /** 完全访问：连禁止规则也放行，仅工具内置安全检查不可绕过。 */
    FULL("full", "完全访问", "放行全部工具调用（含禁止规则）；仅工具内置安全检查不可绕过");

    private final String value;
    private final String label;
    private final String description;

    ChatPermissionLevel(String value, String label, String description) {
        this.value = value;
        this.label = label;
        this.description = description;
    }

    /** 对外传输值（接口入参 / 出参），如 {@code ask} / {@code auto} / {@code full}。 */
    public String value() {
        return value;
    }

    /** 页面展示名称。 */
    public String label() {
        return label;
    }

    /** 页面展示说明。 */
    public String description() {
        return description;
    }

    /**
     * 宽松解析：大小写不敏感，忽略首尾空白。
     *
     * @param raw 原始值
     * @return 匹配的档位；无法识别时返回空
     */
    public static Optional<ChatPermissionLevel> tryFrom(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (ChatPermissionLevel level : values()) {
            if (level.value.equals(normalized) || level.name().toLowerCase(Locale.ROOT).equals(normalized)) {
                return Optional.of(level);
            }
        }
        return Optional.empty();
    }

    /**
     * 严格解析：无法识别时抛 {@link IllegalArgumentException}（由全局异常处理映射为 400）。
     *
     * @param raw 原始值
     * @return 匹配的档位
     */
    public static ChatPermissionLevel from(String raw) {
        return tryFrom(raw).orElseThrow(() -> new IllegalArgumentException(
                "权限档位不合法：" + raw + "（可选：ask / auto / full）"));
    }
}
