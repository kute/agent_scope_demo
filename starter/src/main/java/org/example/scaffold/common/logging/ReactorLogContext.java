package org.example.scaffold.common.logging;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Operators;
import reactor.util.context.Context;

/**
 * Reactor 日志上下文传播：把 Reactor Context 中的链路字段自动同步到当前线程的 MDC。
 *
 * <p>WebFlux 与 Agent 流式事件常在线程池（boundedElastic / 模型回调线程）间切换，仅设置 ThreadLocal MDC
 * 会丢失字段。通过全局操作符提升钩子，在每次信号回调前从 Reactor Context 读取
 * {@code traceId/spanId/runId/sessionId/userId} 写入 MDC，回调结束后恢复原值。
 */
public final class ReactorLogContext {

    private static final String HOOK_KEY = "agentscope.logContext";

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);

    private ReactorLogContext() {
    }

    /**
     * 安装全局 Reactor MDC 提升钩子（幂等，可重复调用）。
     */
    public static void install() {
        if (INSTALLED.compareAndSet(false, true)) {
            Hooks.onEachOperator(
                    HOOK_KEY,
                    Operators.lift((scannable, subscriber) -> new MdcContextLifter<>(subscriber)));
        }
    }

    /** 读取 Reactor Context 中的链路字段，返回空 Map 表示无需写入 MDC。 */
    private static Map<String, String> extractFields(Context context) {
        Map<String, String> fields = new LinkedHashMap<>();
        putField(context, fields, LogContext.TRACE_ID);
        putField(context, fields, LogContext.SPAN_ID);
        putField(context, fields, LogContext.RUN_ID);
        putField(context, fields, LogContext.SESSION_ID);
        putField(context, fields, LogContext.USER_ID);
        return fields;
    }

    private static void putField(Context context, Map<String, String> fields, String key) {
        if (!context.hasKey(key)) {
            return;
        }
        Object value = context.get(key);
        if (value == null) {
            return;
        }
        String text = value.toString();
        if (!text.isBlank()) {
            fields.put(key, text);
        }
    }

    /** CoreSubscriber 包装：在信号回调前把 Reactor Context 字段写入 MDC，回调后恢复。 */
    private static final class MdcContextLifter<T> implements CoreSubscriber<T> {

        private final CoreSubscriber<T> delegate;

        private MdcContextLifter(CoreSubscriber<T> delegate) {
            this.delegate = delegate;
        }

        @Override
        public Context currentContext() {
            return delegate.currentContext();
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(T item) {
            Map<String, String> fields = extractFields(delegate.currentContext());
            if (fields.isEmpty()) {
                delegate.onNext(item);
                return;
            }
            try (LogContext.Scope ignored = LogContext.open(fields)) {
                delegate.onNext(item);
            }
        }

        @Override
        public void onError(Throwable throwable) {
            Map<String, String> fields = extractFields(delegate.currentContext());
            if (fields.isEmpty()) {
                delegate.onError(throwable);
                return;
            }
            try (LogContext.Scope ignored = LogContext.open(fields)) {
                delegate.onError(throwable);
            }
        }

        @Override
        public void onComplete() {
            Map<String, String> fields = extractFields(delegate.currentContext());
            if (fields.isEmpty()) {
                delegate.onComplete();
                return;
            }
            try (LogContext.Scope ignored = LogContext.open(fields)) {
                delegate.onComplete();
            }
        }
    }
}
