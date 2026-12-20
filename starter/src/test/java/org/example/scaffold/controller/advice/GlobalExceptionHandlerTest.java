package org.example.scaffold.controller.advice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.observability.TraceFilter;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/**
 * 全局异常处理测试：统一错误体、状态码保留、traceId 透传与未知异常脱敏。
 */
class GlobalExceptionHandlerTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    private final WebTestClient client = WebTestClient
            .bindToController(new TestController())
            .controllerAdvice(new GlobalExceptionHandler())
            .webFilter(new TraceFilter())
            .build();

    @Test
    void apiExceptionShouldKeepCodeStatusAndDetails() {
        client.get().uri("/test/api-exception")
                .header("X-Trace-Id", TRACE_ID)
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().valueEquals("X-Trace-Id", TRACE_ID)
                .expectBody()
                .jsonPath("$.code").isEqualTo("RUN_NOT_FOUND")
                .jsonPath("$.message").isEqualTo("任务不存在")
                .jsonPath("$.traceId").isEqualTo(TRACE_ID)
                .jsonPath("$.details.activeRunId").isEqualTo("run-active-1")
                .jsonPath("$.stackTrace").doesNotExist();
    }

    @Test
    void illegalArgumentShouldMapToInvalidArgument() {
        client.get().uri("/test/illegal-argument")
                .header("X-Trace-Id", TRACE_ID)
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT")
                .jsonPath("$.message").isEqualTo("输入过长")
                .jsonPath("$.traceId").isEqualTo(TRACE_ID)
                .jsonPath("$.details").doesNotExist();
    }

    @Test
    void responseStatusExceptionShouldPreserveStatusAndMapGenericCode() {
        client.get().uri("/test/status-exception")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.code").isEqualTo("CONFLICT")
                .jsonPath("$.message").isEqualTo("资源状态冲突")
                .jsonPath("$.traceId").isNotEmpty();
    }

    @Test
    void unexpectedExceptionShouldBeSanitizedAsInternalError() {
        client.get().uri("/test/unexpected")
                .header("X-Trace-Id", TRACE_ID)
                .exchange()
                .expectStatus().is5xxServerError()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INTERNAL_ERROR")
                .jsonPath("$.message").isEqualTo("服务内部错误，请稍后重试")
                .jsonPath("$.traceId").isEqualTo(TRACE_ID)
                .consumeWith(result -> assertThat(
                                new String(result.getResponseBody(), java.nio.charset.StandardCharsets.UTF_8))
                        .doesNotContain("敏感异常细节")
                        .doesNotContain("RuntimeException"));
    }

    @RestController
    static class TestController {

        @GetMapping("/test/api-exception")
        Mono<Void> apiException() {
            return Mono.error(new ApiException(
                    "RUN_NOT_FOUND",
                    HttpStatus.NOT_FOUND,
                    "任务不存在",
                    Map.of("activeRunId", "run-active-1")));
        }

        @GetMapping("/test/illegal-argument")
        Mono<Void> illegalArgument() {
            return Mono.error(new IllegalArgumentException("输入过长"));
        }

        @GetMapping("/test/status-exception")
        Mono<Void> statusException() {
            return Mono.error(new ResponseStatusException(HttpStatus.CONFLICT, "资源状态冲突"));
        }

        @GetMapping("/test/unexpected")
        Mono<Void> unexpected() {
            return Mono.error(new RuntimeException("敏感异常细节"));
        }
    }
}
