package org.example.scaffold.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.Model;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/**
 * 模型调用耗时中间件测试：正常完成/异常/取消的日志与指标，且日志不包含消息正文。
 */
class ModelLatencyMiddlewareTest {

    private SimpleMeterRegistry registry;
    private Logger logger;
    private AbstractAppender appender;
    private final List<String> capturedLogs = new CopyOnWriteArrayList<>();
    private ModelLatencyMiddleware middleware;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        middleware = new ModelLatencyMiddleware(new AgentMetrics(registry));
        logger = (Logger) LogManager.getLogger(ModelLatencyMiddleware.class);
        appender = new AbstractAppender("test-capture", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                capturedLogs.add(event.getMessage().getFormattedMessage());
            }
        };
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.removeAppender(appender);
        appender.stop();
        capturedLogs.clear();
        registry.close();
    }

    @Test
    void shouldRecordSuccessLogsWithoutMessageContent() {
        Model model = mock(Model.class);
        when(model.getModelName()).thenReturn("test-model");
        Msg secret = Msg.builder()
                .role(MsgRole.USER)
                .name("user")
                .textContent("绝不能出现在日志里的正文")
                .build();
        ModelCallInput input = new ModelCallInput(List.of(secret), List.of(), null, model);
        ModelCallEndEvent end = mock(ModelCallEndEvent.class);
        ChatUsage usage = mock(ChatUsage.class);
        when(usage.getInputTokens()).thenReturn(12);
        when(usage.getOutputTokens()).thenReturn(7);
        when(usage.getTotalTokens()).thenReturn(19);
        when(end.getUsage()).thenReturn(usage);
        RuntimeContext context = RuntimeContext.builder()
                .sessionId("s-1")
                .userId("u-1")
                .put(RuntimeContextKeys.RUN_ID, "run-1")
                .put(RuntimeContextKeys.TRACE_ID, "trace-12345678")
                .build();
        Agent agent = mock(Agent.class);

        List<AgentEvent> events = middleware.onModelCall(
                agent, context, input, ignored -> Flux.just(end)).collectList().block();

        assertNotNull(events);
        assertEquals(1, events.size());
        Timer duration = registry.find("agent.model.duration")
                .tag("model", "test-model")
                .tag("status", "SUCCESS")
                .timer();
        assertNotNull(duration);
        assertEquals(1, duration.count());
        Timer ttft = registry.find("agent.model.ttft").tag("model", "test-model").timer();
        assertNotNull(ttft);
        assertEquals(1, ttft.count());

        String log = joinedLogs();
        assertTrue(log.contains("traceId=trace-12345678"));
        assertTrue(log.contains("runId=run-1"));
        assertTrue(log.contains("model=test-model"));
        assertTrue(log.contains("status=SUCCESS"));
        assertTrue(log.contains("durationMs="));
        assertTrue(log.contains("totalTokens=19"));
        assertTrue(!log.contains("绝不能出现在日志里的正文"), "日志不得包含消息正文");
    }

    @Test
    void shouldRecordErrorStatus() {
        Model model = mock(Model.class);
        when(model.getModelName()).thenReturn("error-model");
        ModelCallInput input = new ModelCallInput(List.of(), List.of(), null, model);
        RuntimeContext context = RuntimeContext.builder().sessionId("s-1").userId("u-1").build();

        middleware.onModelCall(mock(Agent.class), context, input,
                        ignored -> Flux.error(new IllegalStateException("provider down")))
                .onErrorResume(error -> Flux.empty())
                .collectList()
                .block();

        Timer duration = registry.find("agent.model.duration")
                .tag("model", "error-model")
                .tag("status", "ERROR")
                .timer();
        assertNotNull(duration);
        assertEquals(1, duration.count());
        assertTrue(joinedLogs().contains("status=ERROR"));
    }

    @Test
    void shouldRecordCancelledStatusWithoutTtft() {
        Model model = mock(Model.class);
        when(model.getModelName()).thenReturn("cancel-model");
        ModelCallInput input = new ModelCallInput(List.of(), List.of(), null, model);
        RuntimeContext context = RuntimeContext.builder().sessionId("s-1").userId("u-1").build();

        middleware.onModelCall(mock(Agent.class), context, input,
                        ignored -> Flux.<AgentEvent>never())
                .subscribe()
                .dispose();

        Timer duration = registry.find("agent.model.duration")
                .tag("model", "cancel-model")
                .tag("status", "CANCELLED")
                .timer();
        assertNotNull(duration);
        assertEquals(1, duration.count());
        assertNull(registry.find("agent.model.ttft").tag("model", "cancel-model").timer());
        assertTrue(joinedLogs().contains("status=CANCELLED"));
    }

    private String joinedLogs() {
        StringBuilder builder = new StringBuilder();
        for (String message : capturedLogs) {
            builder.append(message).append('\n');
        }
        return builder.toString();
    }
}
