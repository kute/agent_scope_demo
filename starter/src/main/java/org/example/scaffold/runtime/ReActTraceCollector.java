package org.example.scaffold.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;

/**
 * ReAct 过程追踪的侧通道收集器。
 *
 * <p>为什么需要侧通道：提示词注入与上下文注入只能在中间件钩子（{@code onSystemPrompt} /
 * {@code onModelCall}）里拿到，而中间件钩子不能直接往 SDK 事件流里追加事件；
 * 往 SDK 事件流里塞自定义事件又可能影响 Harness 内部的块组装。
 *
 * <p>因此这里采用「中间件写入、运行时排出」的侧通道：
 * <ol>
 *   <li>{@code ReActTraceMiddleware} 在钩子里把追踪事件写入本收集器；</li>
 *   <li>{@code DefaultAgentRuntime} 在映射每个 SDK 事件之前先排出待发送追踪事件，
 *       保证追踪事件不会晚于其对应的模型输出。</li>
 * </ol>
 *
 * <p>线程安全：内部使用并发队列与原子计数；{@link #drain(String)} 会清空该 run 的待发送队列。
 * 每次 run 结束必须调用 {@link #clear(String)}，避免内存泄漏。
 */
public class ReActTraceCollector {

    /** 每个 run 的待发送追踪事件队列。 */
    private final ConcurrentMap<String, Queue<AgentRuntimeEvent>> pending = new ConcurrentHashMap<>();

    /** 每个 run 的模型调用序号（从 1 开始）。 */
    private final ConcurrentMap<String, AtomicInteger> callCounters = new ConcurrentHashMap<>();

    /**
     * 写入一条追踪事件；runId 为空或事件为空时直接忽略。
     *
     * @param runId 运行标识
     * @param event 追踪事件
     */
    public void publish(String runId, AgentRuntimeEvent event) {
        if (runId == null || runId.isBlank() || event == null) {
            return;
        }
        pending.computeIfAbsent(runId, key -> new ConcurrentLinkedQueue<>()).add(event);
    }

    /**
     * 申请本 run 的下一个模型调用序号。
     *
     * @param runId 运行标识
     * @return 从 1 递增的调用序号
     */
    public int nextCallIndex(String runId) {
        if (runId == null || runId.isBlank()) {
            return 0;
        }
        return callCounters.computeIfAbsent(runId, key -> new AtomicInteger()).incrementAndGet();
    }

    /**
     * 排出并清空该 run 当前累积的追踪事件。
     *
     * @param runId 运行标识
     * @return 待发送事件快照；无事件时返回空列表
     */
    public List<AgentRuntimeEvent> drain(String runId) {
        if (runId == null || runId.isBlank()) {
            return List.of();
        }
        Queue<AgentRuntimeEvent> queue = pending.remove(runId);
        if (queue == null || queue.isEmpty()) {
            return List.of();
        }
        List<AgentRuntimeEvent> events = new ArrayList<>(queue);
        queue.clear();
        return events;
    }

    /**
     * 清理该 run 的全部追踪状态；run 结束时必须调用。
     *
     * @param runId 运行标识
     */
    public void clear(String runId) {
        if (runId == null || runId.isBlank()) {
            return;
        }
        pending.remove(runId);
        callCounters.remove(runId);
    }
}
