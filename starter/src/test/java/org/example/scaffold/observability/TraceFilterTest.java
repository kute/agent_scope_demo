package org.example.scaffold.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * TraceFilter 测试：请求头解析、响应头回写、交换属性与 Reactor Context 透传。
 */
class TraceFilterTest {

    private static final String TRACE_A = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACE_B = "0123456789abcdef0123456789abcdef";

    @Test
    void shouldWriteTraceIdToAttributeResponseAndReactorContext() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/test")
                        .header(TraceIds.TRACEPARENT, "00-" + TRACE_A + "-00f067aa0ba902b7-01")
                        .header(TraceIds.X_TRACE_ID, TRACE_B));
        AtomicReference<String> captured = new AtomicReference<>();
        TraceFilter filter = new TraceFilter();

        filter.filter(exchange, ex -> Mono.deferContextual(context -> {
            captured.set(context.get(TraceFilter.CONTEXT_KEY));
            return Mono.empty();
        })).block();

        assertEquals(TRACE_A, captured.get());
        assertEquals(TRACE_A, TraceFilter.attribute(exchange));
        assertEquals(TRACE_A, exchange.getResponse().getHeaders().getFirst(TraceIds.TRACE_ID_HEADER));
    }

    @Test
    void shouldGenerateTraceIdWhenHeaderMissing() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/test"));
        TraceFilter filter = new TraceFilter();

        filter.filter(exchange, ex -> Mono.empty()).block();

        String traceId = TraceFilter.attribute(exchange);
        assertNotNull(traceId);
        assertTrue(traceId.matches("[0-9a-f]{32}"));
        assertEquals(traceId, exchange.getResponse().getHeaders().getFirst(TraceIds.TRACE_ID_HEADER));
        assertEquals("", TraceFilter.attribute(MockServerWebExchange.from(
                MockServerHttpRequest.get("/other"))));
    }
}
