package org.example.scaffold.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * TraceId 解析测试：优先级、合法性校验与随机生成。
 */
class TraceIdsTest {

    private static final String TRACE_A = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACE_B = "0123456789abcdef0123456789abcdef";
    private static final String TRACE_C = "fedcba9876543210fedcba9876543210";
    private static final String TRACE_SPAN = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    @Test
    void shouldFollowPriorityTraceparentThenTraceIdThenRequestId() {
        Map<String, String> headers = Map.of(
                TraceIds.TRACEPARENT,
                "00-" + TRACE_A + "-00f067aa0ba902b7-01",
                TraceIds.X_TRACE_ID, TRACE_B,
                TraceIds.X_REQUEST_ID, "req-12345678");
        assertEquals(TRACE_A, TraceIds.resolve(headers::get));
        assertEquals(TRACE_A, TraceIds.parseTraceparent(
                "00-" + TRACE_A + "-00f067aa0ba902b7-01"));

        Map<String, String> withoutTraceparent = Map.of(
                TraceIds.X_TRACE_ID, TRACE_B,
                TraceIds.X_REQUEST_ID, "req-12345678");
        assertEquals(TRACE_B, TraceIds.resolve(withoutTraceparent::get));

        Map<String, String> onlyRequestId = Map.of(TraceIds.X_REQUEST_ID, "req-12345678");
        assertEquals("req-12345678", TraceIds.resolve(onlyRequestId::get));
    }

    @Test
    void shouldFallbackToActiveSpanThenRandom() {
        assertEquals(TRACE_SPAN, TraceIds.resolve(name -> null, () -> TRACE_SPAN));

        String generated = TraceIds.resolve(name -> null, () -> "invalid");
        assertNotNull(generated);
        assertTrue(generated.matches("[0-9a-f]{32}"));
        assertTrue(generated.chars().anyMatch(ch -> ch != '0'));

        String random = TraceIds.randomTraceId();
        assertTrue(random.matches("[0-9a-f]{32}"));
    }

    @Test
    void shouldRejectInvalidTraceparentAndZeroValues() {
        assertNull(TraceIds.parseTraceparent(null));
        assertNull(TraceIds.parseTraceparent(""));
        assertNull(TraceIds.parseTraceparent("00-" + TRACE_A + "-00f067aa0ba902b7"));
        assertNull(TraceIds.parseTraceparent(
                "ff-" + TRACE_A + "-00f067aa0ba902b7-01"));
        assertNull(TraceIds.parseTraceparent(
                "00-" + "0".repeat(32) + "-00f067aa0ba902b7-01"));
        assertNull(TraceIds.parseTraceparent(
                "00-" + TRACE_A + "-" + "0".repeat(16) + "-01"));
        assertNull(TraceIds.parseTraceparent(
                "00-" + TRACE_A + "-00f067aa0ba902b7-zz"));
        assertEquals(TRACE_A, TraceIds.parseTraceparent(
                "00-" + TRACE_A.toUpperCase() + "-00f067aa0ba902b7-01"));

        assertNull(TraceIds.normalizeTraceId("0".repeat(32)));
        assertNull(TraceIds.normalizeTraceId("xyz"));
        assertEquals(TRACE_C, TraceIds.normalizeTraceId(" " + TRACE_C.toUpperCase() + " "));

        assertNull(TraceIds.normalizeHeaderId("short"));
        assertNull(TraceIds.normalizeHeaderId("00000000"));
        assertNull(TraceIds.normalizeHeaderId("bad value!"));
        assertEquals("req-12345678", TraceIds.normalizeHeaderId(" req-12345678 "));
    }

    @Test
    void shouldFallbackWhenActiveSpanSupplierThrows() {
        String traceId = TraceIds.resolve(name -> null, () -> {
            throw new IllegalStateException("no span");
        });
        assertTrue(traceId.matches("[0-9a-f]{32}"));
    }
}
