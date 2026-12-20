package org.example.scaffold.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.example.scaffold.observability.TraceFilter;
import org.example.scaffold.observability.TraceIds;
import org.example.scaffold.properties.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * 鉴权过滤器测试：公开路径放行、缺省/无效凭据拒绝、两种请求头认证、身份写入与 traceId 一致。
 */
class AuthWebFilterTest {

    private static final String API_KEY = "test-api-key-123456";
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    private AuthProperties enabledProperties() {
        AuthProperties properties = new AuthProperties();
        properties.setEnabled(true);
        properties.setApiKey(API_KEY);
        properties.setApiKeyUserId("alice");
        properties.setApiKeyRoles(List.of("USER", "ADMIN"));
        return properties;
    }

    private AuthWebFilter filter(AuthProperties properties) {
        return new AuthWebFilter(
                new ApiKeyIdentityProvider(properties),
                new ObjectMapper(),
                properties);
    }

    private MockServerWebExchange exchangeWithTrace(MockServerHttpRequest.BaseBuilder<?> request) {
        return MockServerWebExchange.from(
                request.header(TraceIds.X_TRACE_ID, TRACE_ID).build());
    }

    @Test
    void publicPathShouldPassWithoutCredentials() {
        AuthWebFilter filter = filter(enabledProperties());
        MockServerWebExchange exchange = exchangeWithTrace(MockServerHttpRequest.get("/health"));
        exchange.getAttributes().put("chain-called", Boolean.FALSE);

        filter.filter(exchange, chainMarker()).block();

        assertEquals(Boolean.TRUE, exchange.getAttribute("chain-called"));
        assertEquals(null, exchange.getResponse().getStatusCode());
        assertFalse(AuthWebFilter.identity(exchange).isPresent());
    }

    @Test
    void missingOrInvalidCredentialsShouldReturn401WithTraceId() {
        AuthProperties properties = enabledProperties();
        AuthWebFilter filter = filter(properties);

        for (MockServerHttpRequest.BaseBuilder<?> request : List.of(
                MockServerHttpRequest.get("/api/model/config"),
                MockServerHttpRequest.get("/api/model/config")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer wrong-key"),
                MockServerHttpRequest.get("/api/model/config")
                        .header("X-API-Key", API_KEY + "x"),
                MockServerHttpRequest.get("/api/model/config")
                        .header(HttpHeaders.AUTHORIZATION, "Basic " + API_KEY))) {
            MockServerWebExchange exchange = exchangeWithTrace(request);
            new TraceFilter()
                    .filter(exchange, ex -> filter.filter(ex, chainMarker()))
                    .block();

            assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
            String body = exchange.getResponse().getBodyAsString().block();
            assertTrue(body.contains("\"code\":\"AUTH_REQUIRED\""), body);
            assertTrue(body.contains("\"traceId\":\"" + TRACE_ID + "\""), body);
            assertFalse(body.contains("wrong-key"));
            assertFalse(body.contains(API_KEY));
            assertFalse(Boolean.TRUE.equals(exchange.getAttribute("chain-called")));
        }
    }

    @Test
    void bearerAndApiKeyHeadersShouldAuthenticateAndExposeIdentity() {
        AuthProperties properties = enabledProperties();
        AuthWebFilter filter = filter(properties);

        for (MockServerHttpRequest.BaseBuilder<?> request : List.of(
                MockServerHttpRequest.get("/api/chat/runs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + API_KEY),
                MockServerHttpRequest.get("/api/chat/runs")
                        .header("X-API-Key", API_KEY))) {
            MockServerWebExchange exchange = MockServerWebExchange.from(request.build());
            filter.filter(exchange, ex -> {
                RequestIdentity identity = AuthWebFilter.identity(ex).orElseThrow();
                assertEquals("alice", identity.userId());
                assertTrue(identity.hasRole("user"));
                assertTrue(identity.hasRole("ADMIN"));
                assertFalse(identity.hasRole("GUEST"));
                exchange.getAttributes().put("chain-called", Boolean.TRUE);
                return Mono.empty();
            }).block();
            assertEquals(Boolean.TRUE, exchange.getAttribute("chain-called"));
        }
    }

    @Test
    void blankConfiguredKeyShouldRejectEverything() {
        AuthProperties properties = new AuthProperties();
        properties.setEnabled(true);
        properties.setApiKey("");
        AuthWebFilter filter = filter(properties);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/chat/runs")
                        .header("X-API-Key", "anything")
                        .build());

        filter.filter(exchange, chainMarker()).block();

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
    }

    @Test
    void filterOrderShouldRunAfterTraceFilter() {
        Order traceOrder = TraceFilter.class.getAnnotation(Order.class);
        assertTrue(traceOrder != null);
        assertTrue(filter(enabledProperties()).getOrder() > traceOrder.value());
    }

    /** 链式调用标记：证明请求确实进入后续处理。 */
    private static WebFilterChain chainMarker() {
        return exchange -> {
            exchange.getAttributes().put("chain-called", Boolean.TRUE);
            return Mono.empty();
        };
    }
}
