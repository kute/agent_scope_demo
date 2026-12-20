package org.example.scaffold.observability;

import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * TraceId 解析工具：按固定优先级从请求头、活动 Span 中提取或生成 32 位十六进制 TraceId。
 *
 * <p>解析优先级：{@code traceparent} → {@code X-Trace-Id} → {@code X-Request-Id} →
 * 活动 Span（可选 Supplier）→ 随机 32 位十六进制。非法值（含全零）一律忽略。
 */
public final class TraceIds {

    /** W3C traceparent 请求头。 */
    public static final String TRACEPARENT = "traceparent";
    /** 自定义 TraceId 请求头。 */
    public static final String X_TRACE_ID = "x-trace-id";
    /** 通用请求 ID 请求头。 */
    public static final String X_REQUEST_ID = "x-request-id";
    /** 响应回写的 TraceId 头。 */
    public static final String TRACE_ID_HEADER = "X-Trace-Id";

    /** 请求头读取函数，参数为小写请求头名。 */
    @FunctionalInterface
    public interface HeaderLookup {
        /** 读取请求头值，不存在返回 {@code null}。 */
        String get(String name);
    }

    private static final Pattern HEX = Pattern.compile("^[0-9a-f]+$");
    private static final Pattern SAFE_HEADER_ID = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");

    private TraceIds() {
    }

    /**
     * 解析 TraceId，无活动 Span 时的便捷入口。
     *
     * @param lookup 请求头读取函数
     * @return 合法的 32 位小写十六进制 TraceId
     */
    public static String resolve(HeaderLookup lookup) {
        return resolve(lookup, null);
    }

    /**
     * 按优先级解析 TraceId。
     *
     * @param lookup           请求头读取函数
     * @param activeSpanSource 活动 Span 的 traceId 供应器，可为空
     * @return 合法的 32 位小写十六进制 TraceId
     */
    public static String resolve(HeaderLookup lookup, Supplier<String> activeSpanSource) {
        if (lookup != null) {
            String fromTraceparent = parseTraceparent(lookup.get(TRACEPARENT));
            if (fromTraceparent != null) {
                return fromTraceparent;
            }
            String fromTraceId = normalizeHeaderId(lookup.get(X_TRACE_ID));
            if (fromTraceId != null) {
                return fromTraceId;
            }
            String fromRequestId = normalizeHeaderId(lookup.get(X_REQUEST_ID));
            if (fromRequestId != null) {
                return fromRequestId;
            }
        }
        if (activeSpanSource != null) {
            try {
                String fromSpan = normalizeTraceId(activeSpanSource.get());
                if (fromSpan != null) {
                    return fromSpan;
                }
            } catch (Exception ignored) {
                // 活动 Span 不可用时回退到随机值，不影响主链路。
            }
        }
        return randomTraceId();
    }

    /**
     * 解析 W3C traceparent，格式 {@code version-traceId-parentId-flags}。
     *
     * @param traceparent 原始请求头
     * @return 合法 traceId；非法返回 {@code null}
     */
    public static String parseTraceparent(String traceparent) {
        if (traceparent == null || traceparent.isBlank()) {
            return null;
        }
        String[] parts = traceparent.trim().split("-");
        if (parts.length != 4) {
            return null;
        }
        String version = parts[0].toLowerCase(Locale.ROOT);
        String traceId = parts[1].toLowerCase(Locale.ROOT);
        String parentId = parts[2].toLowerCase(Locale.ROOT);
        String flags = parts[3].toLowerCase(Locale.ROOT);
        if (version.length() != 2 || !HEX.matcher(version).matches() || "ff".equals(version)) {
            return null;
        }
        if (traceId.length() != 32 || !HEX.matcher(traceId).matches() || allZero(traceId)) {
            return null;
        }
        if (parentId.length() != 16 || !HEX.matcher(parentId).matches() || allZero(parentId)) {
            return null;
        }
        if (flags.length() != 2 || !HEX.matcher(flags).matches()) {
            return null;
        }
        return traceId;
    }

    /** 校验 32 位十六进制 TraceId，非法或全零返回 null。 */
    public static String normalizeTraceId(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.length() != 32 || !HEX.matcher(value).matches() || allZero(value)) {
            return null;
        }
        return value;
    }

    /** 校验通用请求头 ID，允许 8-64 位字母数字与 ._-；返回原值去除空白。 */
    public static String normalizeHeaderId(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (!SAFE_HEADER_ID.matcher(value).matches()) {
            return null;
        }
        // 纯十六进制且全零视为非法；其他字符仅检查是否全为 0。
        if (value.chars().allMatch(ch -> ch == '0')) {
            return null;
        }
        return value;
    }

    /** 生成随机 32 位小数十六进制 TraceId（非全零）。 */
    public static String randomTraceId() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        long high = random.nextLong();
        long low = random.nextLong();
        if (high == 0L && low == 0L) {
            high = 1L;
        }
        return String.format("%016x%016x", high, low);
    }

    /** 生成随机 16 位十六进制 SpanId（非全零）。 */
    public static String randomSpanId() {
        long value = ThreadLocalRandom.current().nextLong();
        if (value == 0L) {
            value = 1L;
        }
        return String.format("%016x", value);
    }

    private static boolean allZero(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }
}
