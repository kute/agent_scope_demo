package org.example.scaffold.chat.worker;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * 测试用可控 {@link AgentRuntime}：按 runId 暴露事件 Sink，记录订阅次数、取消调用与最近命令。
 */
final class FakeAgentRuntime implements AgentRuntime {

    private final Map<String, Sinks.Many<AgentRuntimeEvent>> sinks = new ConcurrentHashMap<>();
    private final Map<String, CountDownLatch> subscribedLatches = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> subscribeCounts = new ConcurrentHashMap<>();
    private final Map<String, AgentCommand> commands = new ConcurrentHashMap<>();
    private final Map<String, Runnable> cancelActions = new ConcurrentHashMap<>();
    private final List<String> cancelCalls = new CopyOnWriteArrayList<>();
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    /** 获取指定 run 的事件 Sink（不存在时创建单播缓冲 Sink）。 */
    Sinks.Many<AgentRuntimeEvent> sink(String runId) {
        return sinks.computeIfAbsent(runId, key -> Sinks.many().unicast().onBackpressureBuffer());
    }

    /** 向指定 run 推送事件。 */
    void emit(String runId, AgentRuntimeEvent event) {
        sink(runId).tryEmitNext(event);
    }

    /** 结束指定 run 的运行时事件流。 */
    void complete(String runId) {
        sink(runId).tryEmitComplete();
    }

    /** 等待运行时流被订阅。 */
    boolean awaitSubscribed(String runId, Duration timeout) {
        try {
            return subscribedLatch(runId).await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 运行时流被订阅的 CountDownLatch。 */
    CountDownLatch subscribedLatch(String runId) {
        return subscribedLatches.computeIfAbsent(runId, key -> new CountDownLatch(1));
    }

    /** 订阅次数。 */
    int subscribeCount(String runId) {
        AtomicInteger count = subscribeCounts.get(runId);
        return count == null ? 0 : count.get();
    }

    /** 最近一次 stream 收到的命令。 */
    AgentCommand command(String runId) {
        return commands.get(runId);
    }

    /** 取消调用记录。 */
    List<String> cancelCalls() {
        return List.copyOf(cancelCalls);
    }

    /** 注册取消时触发的动作。 */
    void onCancel(String runId, Runnable action) {
        cancelActions.put(runId, action);
    }

    @Override
    public Flux<AgentRuntimeEvent> stream(AgentCommand command) {
        String runId = command.runId();
        commands.put(runId, command);
        return Flux.defer(() -> {
            subscribeCounts.computeIfAbsent(runId, key -> new AtomicInteger()).incrementAndGet();
            running.add(runId);
            return sink(runId)
                    .asFlux()
                    .doOnSubscribe(subscription -> subscribedLatch(runId).countDown())
                    .doFinally(signal -> running.remove(runId));
        });
    }

    @Override
    public boolean cancel(String runId) {
        cancelCalls.add(runId);
        Runnable action = cancelActions.remove(runId);
        if (action != null) {
            action.run();
        }
        return true;
    }

    @Override
    public boolean isRunning(String runId) {
        return running.contains(runId);
    }
}
