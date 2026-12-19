package org.example.scaffold.component.tools;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 自定义工具集合（注解方式）：使用 {@code @Tool} + {@code @ToolParam} 声明工具，
 * 由 {@code Toolkit#registerTool(Object)} 通过反射自动生成 JSON Schema。
 *
 * <p>要点：
 * <ul>
 *   <li>{@code name} 未指定时默认取方法名；描述会展示给模型；</li>
 *   <li>{@code readOnly = true} 表示只读工具（Plan Mode 只允许只读工具执行）；</li>
 *   <li>{@code concurrencySafe = true} 表示可与其他工具并发执行；</li>
 *   <li>没有 {@code @ToolParam} 的参数会被框架自动注入。例如 {@link RuntimeContext}
 *       由调用方通过 {@code RuntimeContext.builder().userId(...)} 传入，
 *       模型看不到它，也不会出现在工具 Schema 中。</li>
 * </ul>
 */
public class WorkspaceTools {

    /** 笔记根目录，通常为 {@code <workspace>/notes}。 */
    private final Path notesRoot;

    public WorkspaceTools(Path notesRoot) {
        this.notesRoot = notesRoot.toAbsolutePath().normalize();
    }

    /**
     * 工具 1：获取指定时区的当前时间（只读、并发安全）。
     */
    @Tool(
            name = "get_current_time",
            description = "返回指定 IANA 时区（例如 Asia/Shanghai）的当前日期时间。",
            readOnly = true,
            concurrencySafe = true)
    public String getCurrentTime(
            @ToolParam(name = "timezone", description = "IANA 时区标识，例如 Asia/Shanghai")
                    String timezone) {
        try {
            ZoneId zone = ZoneId.of(timezone);
            return LocalDateTime.now(zone).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) + " (" + zone + ")";
        } catch (Exception e) {
            return "无效时区: " + timezone + "，示例: Asia/Shanghai";
        }
    }

    /**
     * 工具 2：四则运算计算器（支持括号、小数、一元负号）。
     *
     * <p>之所以自己实现一个小型递归下降解析器，而不是调用脚本引擎，
     * 是为了展示“纯 Java 业务工具”的写法，同时避免在 JDK 17 中引入 Nashorn 依赖。
     */
    @Tool(
            name = "calculate",
            description = "计算四则运算表达式，支持加(+)、减(-)、乘(*)、除(/)和括号，例如 (1+2)*3/4。",
            readOnly = true,
            concurrencySafe = true)
    public String calculate(
            @ToolParam(name = "expression", description = "待计算的算术表达式")
                    String expression) {
        try {
            double value = new ExpressionParser(expression).parse();
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                return "计算结果无效（可能除以 0）";
            }
            // 整数结果不带小数点，阅读更自然。
            if (value == Math.rint(value) && Math.abs(value) < 1e15) {
                return expression + " = " + (long) value;
            }
            return expression + " = " + value;
        } catch (Exception e) {
            return "表达式无法解析: " + expression + "（" + e.getMessage() + "）";
        }
    }

    /**
     * 工具 3：保存一条笔记到工作区 {@code notes/<userId>/<title>.md}。
     *
     * <p>{@code RuntimeContext ctx} 没有 {@code @ToolParam} 注解，由框架自动注入；
     * 工具内部可据此按用户隔离数据。
     */
    @Tool(
            name = "save_note",
            description = "把一条笔记以 Markdown 文件保存到工作区 notes 目录，按当前用户隔离。",
            readOnly = false,
            concurrencySafe = false)
    public String saveNote(
            @ToolParam(name = "title", description = "笔记标题，将作为文件名（不含扩展名）")
                    String title,
            @ToolParam(name = "content", description = "笔记正文（Markdown 文本）")
                    String content,
            RuntimeContext ctx) {
        String userId = safeSegment(ctx == null || ctx.getUserId() == null ? "anonymous" : ctx.getUserId());
        String fileName = safeSegment(title) + ".md";
        Path dir = notesRoot.resolve(userId);
        Path target = dir.resolve(fileName).normalize();
        // 二次校验，防止通过标题构造路径穿越。
        if (!target.startsWith(dir)) {
            return "非法标题，拒绝写入: " + title;
        }
        try {
            Files.createDirectories(dir);
            Files.writeString(target, content == null ? "" : content, StandardCharsets.UTF_8);
            return "笔记已保存: " + notesRoot.relativize(target);
        } catch (IOException e) {
            return "保存笔记失败: " + e.getMessage();
        }
    }

    /** 把标题等用户输入清理成安全的文件名片段。 */
    static String safeSegment(String raw) {
        if (raw == null || raw.isBlank()) {
            return "note";
        }
        String cleaned = raw.trim().replaceAll("[^\\p{L}\\p{N}_-]", "_");
        return cleaned.isBlank() ? "note" : cleaned;
    }

    /**
     * 极简四则运算解析器：递归下降，支持 {@code + - * /}、括号、小数点与一元负号。
     */
    private static final class ExpressionParser {
        private final String s;
        private int pos;

        ExpressionParser(String s) {
            this.s = s == null ? "" : s;
        }

        double parse() {
            double value = parseExpression();
            skipSpaces();
            if (pos < s.length()) {
                throw new IllegalArgumentException("位置 " + pos + " 存在无法识别的内容");
            }
            return value;
        }

        private double parseExpression() {
            double value = parseTerm();
            while (true) {
                skipSpaces();
                if (match('+')) {
                    value += parseTerm();
                } else if (match('-')) {
                    value -= parseTerm();
                } else {
                    return value;
                }
            }
        }

        private double parseTerm() {
            double value = parseFactor();
            while (true) {
                skipSpaces();
                if (match('*')) {
                    value *= parseFactor();
                } else if (match('/')) {
                    double divisor = parseFactor();
                    if (divisor == 0) {
                        throw new IllegalArgumentException("除数不能为 0");
                    }
                    value /= divisor;
                } else {
                    return value;
                }
            }
        }

        private double parseFactor() {
            skipSpaces();
            if (match('+')) {
                return parseFactor();
            }
            if (match('-')) {
                return -parseFactor();
            }
            if (match('(')) {
                double value = parseExpression();
                skipSpaces();
                if (!match(')')) {
                    throw new IllegalArgumentException("缺少右括号");
                }
                return value;
            }
            return parseNumber();
        }

        private double parseNumber() {
            skipSpaces();
            int start = pos;
            while (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("位置 " + pos + " 处应为数字");
            }
            String token = s.substring(start, pos);
            if (token.equals(".")) {
                throw new IllegalArgumentException("无效数字 '.'");
            }
            return Double.parseDouble(token);
        }

        private boolean match(char expected) {
            if (pos < s.length() && s.charAt(pos) == expected) {
                pos++;
                return true;
            }
            return false;
        }

        private void skipSpaces() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "ExpressionParser[%s]", s);
        }
    }
}
