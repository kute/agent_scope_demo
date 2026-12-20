package org.example.scaffold.chat.memory;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.queue.RunCommandHandler;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.chat.queue.RunQueueUnavailableException;

/**
 * 内存任务队列：仅用于单元测试与本地 {@code demo.run.queue=memory} 演示。
 *
 * <p>限制：进程内有效，重启丢失；无跨实例分发与持久化语义。生产必须使用 Kafka 队列。
 * 消费循环单线程按 FIFO 顺序处理命令；{@link #enqueue} 在队列满时抛出
 * {@link RunQueueUnavailableException}，与 Kafka 不可用语义保持一致。
 */
@Slf4j
public class InMemoryRunQueue implements RunQueue {

    private final BlockingQueue<RunCommand> queue;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger pending = new AtomicInteger();
    private final Object idleMonitor = new Object();
    private volatile boolean paused;

    private volatile ExecutorService consumer;
    private volatile RunCommandHandler handler;

    /**
     * 创建内存队列。
     *
     * @param capacity 队列容量（必须大于 0）
     */
    public InMemoryRunQueue(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("内存队列容量必须大于 0");
        }
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    @Override
    public void enqueue(RunCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("命令不能为空");
        }
        if (!queue.offer(command)) {
            throw new RunQueueUnavailableException("内存任务队列已满");
        }
        pending.incrementAndGet();
    }

    @Override
    public synchronized void start(RunCommandHandler handler) {
        Objects.requireNonNull(handler, "handler 不能为空");
        if (running.get()) {
            return;
        }
        this.handler = handler;
        running.set(true);
        this.consumer = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "in-memory-run-queue");
            thread.setDaemon(true);
            return thread;
        });
        this.consumer.submit(this::consumeLoop);
        log.info("[queue] 内存任务队列已启动");
    }

    @Override
    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ExecutorService executor = this.consumer;
        if (executor != null) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        log.info("[queue] 内存任务队列已停止");
    }

    @Override
    public void pause() {
        paused = true;
    }

    @Override
    public void resume() {
        paused = false;
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /**
     * 等待当前已入队命令全部处理完成（测试辅助）。
     *
     * @param timeout 最长等待时间
     * @return 在超时前全部处理完成返回 {@code true}
     */
    public boolean awaitIdle(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (idleMonitor) {
            while (pending.get() > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(idleMonitor, remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    /** 当前待处理命令数（测试辅助）。 */
    public int pendingCount() {
        return pending.get();
    }

    private void consumeLoop() {
        while (running.get()) {
            if (paused) {
                try {
                    TimeUnit.MILLISECONDS.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            RunCommand command;
            try {
                command = queue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (command == null) {
                continue;
            }
            try {
                handler.handle(command);
            } catch (RuntimeException e) {
                // 处理器异常只记录日志，避免单条坏命令终止整个消费循环。
                log.error("[queue] 内存队列处理命令失败：runId={}，error={}",
                        command.runId(), e.getClass().getSimpleName());
            } finally {
                pending.decrementAndGet();
                synchronized (idleMonitor) {
                    idleMonitor.notifyAll();
                }
            }
        }
    }
}
