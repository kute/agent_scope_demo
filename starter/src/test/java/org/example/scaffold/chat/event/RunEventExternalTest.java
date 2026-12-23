package org.example.scaffold.chat.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 外部执行事件契约测试。 */
class RunEventExternalTest {

    @Test
    void shouldCreateExternalExecutionRequiredEvent() {
        RunEvent event = RunEvent.externalExecutionRequired(
                "run-1", List.of(new RunPendingToolCall("call-1", "external_sync", "{}")));

        assertEquals(RunEventType.EXTERNAL_EXECUTION_REQUIRED, event.type());
        assertEquals("external_execution_required", event.type().wireName());
        assertFalse(event.isTerminal());
        assertEquals(1, event.pendingToolCalls().size());
    }
}
