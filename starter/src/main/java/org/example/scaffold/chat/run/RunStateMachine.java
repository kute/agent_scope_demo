package org.example.scaffold.chat.run;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

/**
 * run 状态机：穷举允许的 {@code from -> to} 转换，纯 Java 校验，不依赖数据库或 Spring。
 *
 * <p>允许的转换：
 * <ul>
 *   <li>{@code QUEUED} → {@code RUNNING}（Worker 领取）、{@code CANCELLED}（排队取消）、
 *       {@code FAILED}（入队失败）；</li>
 *   <li>{@code RUNNING} → {@code COMPLETED}（正常完成）、{@code FAILED}（异常/超时/租约耗尽）、
 *       {@code CANCELLED}（取消生效）、{@code QUEUED}（租约过期重入队）；</li>
 *   <li>{@code COMPLETED / FAILED / CANCELLED} 为终态，不允许再转换。</li>
 * </ul>
 *
 * <p>数据库 CAS 仍需以 {@code WHERE status=?} 兜底并发竞争；本类用于业务层前置校验与测试穷举。
 */
@Slf4j
public final class RunStateMachine {

    private static final Map<RunStatus, Set<RunStatus>> ALLOWED = buildAllowed();

    private RunStateMachine() {
    }

    private static Map<RunStatus, Set<RunStatus>> buildAllowed() {
        Map<RunStatus, Set<RunStatus>> allowed = new EnumMap<>(RunStatus.class);
        allowed.put(RunStatus.QUEUED, Set.copyOf(EnumSet.of(
                RunStatus.RUNNING,
                RunStatus.CANCELLED,
                RunStatus.FAILED)));
        allowed.put(RunStatus.RUNNING, Set.copyOf(EnumSet.of(
                RunStatus.COMPLETED,
                RunStatus.FAILED,
                RunStatus.CANCELLED,
                RunStatus.QUEUED)));
        for (RunStatus terminal : EnumSet.of(
                RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED)) {
            allowed.put(terminal, Set.of());
        }
        return Map.copyOf(allowed);
    }

    /**
     * 判断状态转换是否允许。
     *
     * @param from 当前状态，不能为空
     * @param to   目标状态，不能为空
     * @return 允许返回 {@code true}
     */
    public static boolean canTransition(RunStatus from, RunStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * 校验状态转换；非法转换记录告警日志并抛出 {@link IllegalStateException}。
     *
     * @param from 当前状态
     * @param to   目标状态
     * @throws IllegalStateException 状态为空或转换非法
     */
    public static void requireTransition(RunStatus from, RunStatus to) {
        if (from == null || to == null) {
            throw new IllegalStateException("run 状态转换的起点与终点均不能为空: " + from + " -> " + to);
        }
        if (!canTransition(from, to)) {
            log.warn("[run] 非法状态转换被拒绝：{} -> {}", from, to);
            throw new IllegalStateException("非法 run 状态转换: " + from + " -> " + to);
        }
    }

    /**
     * 带 runId 上下文的状态转换校验，便于日志定位。
     *
     * @param runId 运行标识，可为空
     * @param from  当前状态
     * @param to    目标状态
     * @throws IllegalStateException 状态为空或转换非法
     */
    public static void requireTransition(String runId, RunStatus from, RunStatus to) {
        try {
            requireTransition(from, to);
        } catch (IllegalStateException e) {
            log.warn("[run] runId={} 非法状态转换：{} -> {}", runId, from, to);
            throw e;
        }
    }

    /**
     * 返回指定状态的允许目标集合（只读）。
     *
     * @param from 当前状态
     * @return 允许的目标状态集合；终态返回空集合
     */
    public static Set<RunStatus> allowedTargets(RunStatus from) {
        return from == null ? Set.of() : ALLOWED.getOrDefault(from, Set.of());
    }
}
