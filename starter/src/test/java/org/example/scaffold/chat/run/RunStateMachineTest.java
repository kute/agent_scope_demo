package org.example.scaffold.chat.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * run 状态机测试：穷举全部 from→to 组合，校验允许集合、非法转换抛异常与终态不可再转换。
 */
class RunStateMachineTest {

    private static final Set<RunStatus> TERMINAL = EnumSet.of(
            RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);

    @Test
    void allowedTransitionsShouldBeExhaustivelyVerified() {
        for (RunStatus from : RunStatus.values()) {
            for (RunStatus to : RunStatus.values()) {
                boolean expected;
                if (from == RunStatus.QUEUED) {
                    expected = to == RunStatus.RUNNING
                            || to == RunStatus.CANCELLED
                            || to == RunStatus.FAILED;
                } else if (from == RunStatus.RUNNING) {
                    expected = to == RunStatus.COMPLETED
                            || to == RunStatus.FAILED
                            || to == RunStatus.CANCELLED
                            || to == RunStatus.QUEUED;
                } else {
                    // 终态不允许任何转换
                    expected = false;
                }
                assertEquals(expected, RunStateMachine.canTransition(from, to),
                        "转换断言失败: " + from + " -> " + to);
                if (expected) {
                    RunStateMachine.requireTransition(from, to);
                } else {
                    assertThrows(
                            IllegalStateException.class,
                            () -> RunStateMachine.requireTransition(from, to),
                            "非法转换应抛异常: " + from + " -> " + to);
                }
            }
        }
    }

    @Test
    void terminalStatusesShouldNotAllowAnyTarget() {
        for (RunStatus terminal : TERMINAL) {
            assertTrue(terminal.isTerminal());
            assertFalse(terminal.isActive());
            assertEquals(Set.of(), RunStateMachine.allowedTargets(terminal));
            for (RunStatus to : RunStatus.values()) {
                assertFalse(RunStateMachine.canTransition(terminal, to));
            }
        }
    }

    @Test
    void activeStatusesShouldExposeActiveKeyAndAllowedTargets() {
        assertEquals("ACTIVE", RunStatus.QUEUED.activeKey());
        assertEquals("ACTIVE", RunStatus.RUNNING.activeKey());
        assertEquals(null, RunStatus.COMPLETED.activeKey());
        assertEquals(null, RunStatus.FAILED.activeKey());
        assertEquals(null, RunStatus.CANCELLED.activeKey());
        assertTrue(RunStatus.QUEUED.isActive());
        assertTrue(RunStatus.RUNNING.isActive());
        assertTrue(RunStatus.QUEUED.isActive() && !RunStatus.QUEUED.isTerminal());

        assertEquals(
                EnumSet.of(RunStatus.RUNNING, RunStatus.CANCELLED, RunStatus.FAILED),
                RunStateMachine.allowedTargets(RunStatus.QUEUED));
        assertEquals(
                EnumSet.of(
                        RunStatus.COMPLETED,
                        RunStatus.FAILED,
                        RunStatus.CANCELLED,
                        RunStatus.QUEUED),
                RunStateMachine.allowedTargets(RunStatus.RUNNING));
    }

    @Test
    void nullInputsShouldBeRejectedSafely() {
        assertFalse(RunStateMachine.canTransition(null, RunStatus.RUNNING));
        assertFalse(RunStateMachine.canTransition(RunStatus.QUEUED, null));
        assertFalse(RunStateMachine.canTransition(null, null));
        assertEquals(Set.of(), RunStateMachine.allowedTargets(null));

        assertThrows(
                IllegalStateException.class,
                () -> RunStateMachine.requireTransition(null, RunStatus.RUNNING));
        assertThrows(
                IllegalStateException.class,
                () -> RunStateMachine.requireTransition(RunStatus.QUEUED, null));
        assertThrows(
                IllegalStateException.class,
                () -> RunStateMachine.requireTransition(null, RunStatus.RUNNING, RunStatus.RUNNING));
        assertThrows(
                IllegalStateException.class,
                () -> RunStateMachine.requireTransition("run-1", RunStatus.COMPLETED, RunStatus.RUNNING));
    }
}
