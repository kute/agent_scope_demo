package org.example.scaffold.chat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.queue.RunCommandHandler;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.chat.queue.RunQueueUnavailableException;

/**
 * 测试用记录型队列：记录入队命令与生命周期调用，可配置入队失败，不启动后台消费线程。
 */
public final class RecordingRunQueue implements RunQueue {

    private final List<RunCommand> commands = new CopyOnWriteArrayList<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean failEnqueue;
    private volatile boolean paused;
    private volatile RunCommandHandler handler;
    private volatile int pauseCount;
    private volatile int resumeCount;
    private volatile int stopCount;

    /** 清空已记录命令。 */
    public void clear() {
        commands.clear();
    }

    /** 设置后续入队是否抛出不可用异常。 */
    public void setFailEnqueue(boolean fail) {
        this.failEnqueue = fail;
    }

    /** 已记录的命令（按入队顺序）。 */
    public List<RunCommand> commands() {
        return List.copyOf(commands);
    }

    /** 最近一次绑定的处理器。 */
    public RunCommandHandler handler() {
        return handler;
    }

    /** 是否被暂停过。 */
    public boolean paused() {
        return paused;
    }

    /** pause 调用次数。 */
    public int pauseCount() {
        return pauseCount;
    }

    /** resume 调用次数。 */
    public int resumeCount() {
        return resumeCount;
    }

    /** stop 调用次数。 */
    public int stopCount() {
        return stopCount;
    }

    @Override
    public void enqueue(RunCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("命令不能为空");
        }
        if (failEnqueue) {
            throw new RunQueueUnavailableException("测试队列不可用");
        }
        commands.add(command);
    }

    @Override
    public void start(RunCommandHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("命令处理器不能为空");
        }
        this.handler = handler;
        running.set(true);
    }

    @Override
    public void stop() {
        stopCount++;
        running.set(false);
    }

    @Override
    public void pause() {
        pauseCount++;
        paused = true;
    }

    @Override
    public void resume() {
        resumeCount++;
        paused = false;
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }
}
