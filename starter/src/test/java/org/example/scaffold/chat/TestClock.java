package org.example.scaffold.chat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 测试用可推进时钟：固定时区 UTC，支持按毫秒或时长推进，便于验证租约、限流与保留窗口。
 */
public final class TestClock extends Clock {

    private final AtomicLong millis;

    /**
     * 创建测试时钟。
     *
     * @param startMillis 初始时间戳（epoch millis）
     */
    public TestClock(long startMillis) {
        this.millis = new AtomicLong(startMillis);
    }

    /** 推进指定时长。 */
    public void advance(Duration duration) {
        if (duration != null) {
            advanceMillis(duration.toMillis());
        }
    }

    /** 推进指定毫秒数。 */
    public void advanceMillis(long deltaMillis) {
        millis.addAndGet(deltaMillis);
    }

    /** 设置当前时间戳。 */
    public void setMillis(long value) {
        millis.set(value);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return Instant.ofEpochMilli(millis.get());
    }

    @Override
    public long millis() {
        return millis.get();
    }
}
