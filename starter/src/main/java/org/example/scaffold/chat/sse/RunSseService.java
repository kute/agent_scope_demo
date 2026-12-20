package org.example.scaffold.chat.sse;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.chat.event.EventCoordinate;
import org.example.scaffold.chat.event.EventLogBounds;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.event.RunEventLogUnavailableException;
import org.example.scaffold.chat.event.RunEventRecord;
import org.example.scaffold.chat.event.RunEventType;
import org.example.scaffold.chat.run.ChatRunService;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.properties.RunProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/**
 * SSE 订阅服务：run 归属校验、{@code Last-Event-ID} 游标校验、事件日志重放 + tail、心跳与数据库终态兜底。
 *
 * <p>协议约定：
 * <ul>
 *   <li>SSE {@code id} 直接使用事件日志坐标 {@code {partition}:{offset}}，不维护额外序号；</li>
 *   <li>{@code Last-Event-ID} 请求头优先，兼容 {@code ?lastEventId=} 查询参数；游标早于分区最早可用
 *       offset 返回 {@code 410 EVENT_CURSOR_EXPIRED}，格式非法或分区不一致返回
 *       {@code 400 INVALID_EVENT_CURSOR}；</li>
 *   <li>无游标且 run 已终态时直接从当前末尾补发合成终态事件，不回放历史增量；无游标且 run 仍在执行时
 *       从分区最早可用位置开始读取（事件日志实现按 runId 过滤，避免漏掉创建后到订阅前产生的事件）；</li>
 *   <li>心跳使用 SSE 注释行（无 {@code id}、不写入事件日志），间隔由 {@code demo.run.sse-heartbeat}
 *       控制，配置为 0 时关闭；</li>
 *   <li>流空闲时按 {@code demo.run.sse-idle-db-check} 查询数据库 run 状态，若数据库已终态但事件流未收到
 *       终态事件，补发一条合成终态事件后结束；配置为 0 时关闭兜底检查；</li>
 *   <li>流开始前的错误通过 {@link ApiException} 交给全局异常处理器返回普通 JSON；流开始后的读取错误
 *       转为 {@code run_failed} 事件结束；客户端断开只取消事件日志订阅，不改变 run 状态。</li>
 * </ul>
 *
 * <p>实现会执行数据库与事件日志阻塞调用，Controller 必须将首次订阅/校验调度到
 * {@link Schedulers#boundedElastic()} 或等价阻塞隔离线程，禁止占用 Netty 事件循环。
 */
@Slf4j
public class RunSseService {

    /** 心跳 SSE 注释文本；前置空格使 Spring 写出 {@code : heartbeat}。 */
    static final String HEARTBEAT_COMMENT = " heartbeat";

    /** 流开始后事件读取失败时合成的失败错误码。 */
    private static final String STREAM_UNAVAILABLE_CODE = "RUNTIME_UNAVAILABLE";

    /** 流开始后事件读取失败时的安全文案。 */
    private static final String STREAM_UNAVAILABLE_MESSAGE = "事件流暂不可用，请稍后重试";

    private final ChatRunService chatRunService;
    private final RunEventLog eventLog;
    private final RunProperties properties;

    /**
     * 创建 SSE 订阅服务。
     *
     * @param chatRunService run 业务服务（归属校验与终态查询）
     * @param eventLog       事件日志
     * @param properties     run 配置（心跳与空闲数据库兜底间隔）
     */
    public RunSseService(
            ChatRunService chatRunService, RunEventLog eventLog, RunProperties properties) {
        if (chatRunService == null || eventLog == null || properties == null) {
            throw new IllegalArgumentException("RunSseService 依赖不能为空");
        }
        this.chatRunService = chatRunService;
        this.eventLog = eventLog;
        this.properties = properties;
    }

    /**
     * 打开 run 的 SSE 事件流。
     *
     * <p>调用线程会同步执行归属校验、游标解析与分区水位查询；Controller 应在
     * {@link Schedulers#boundedElastic()} 上调用本方法，使校验错误以普通 HTTP JSON 返回。
     *
     * @param userId          当前用户标识
     * @param runId           运行标识
     * @param lastEventIdHeader {@code Last-Event-ID} 请求头值，可为空
     * @param lastEventIdQuery {@code lastEventId} 查询参数值，可为空
     * @return SSE 事件流（含心跳注释；出现终态事件后完成）
     * @throws ApiException 归属校验失败 404、游标非法 400、游标过期 410、事件日志不可用 503
     */
    public Flux<ServerSentEvent<RunEvent>> stream(
            String userId,
            String runId,
            String lastEventIdHeader,
            String lastEventIdQuery) {
        AgentRunRecord run = chatRunService.getRun(runId, userId);
        int partition = resolvePartition(runId);
        String rawCursor = hasText(lastEventIdHeader) ? lastEventIdHeader.trim() : null;
        if (rawCursor == null && hasText(lastEventIdQuery)) {
            rawCursor = lastEventIdQuery.trim();
        }

        EventLogBounds bounds = readBounds(partition);
        long startOffset;
        if (rawCursor != null) {
            EventCoordinate cursor = parseCursor(rawCursor);
            if (cursor.partition() != partition) {
                throw new ApiException(
                        ApiErrorCodes.INVALID_EVENT_CURSOR,
                        HttpStatus.BAD_REQUEST,
                        "事件游标分区与目标任务不一致");
            }
            if (cursor.offset() < bounds.earliestOffset()) {
                throw new ApiException(
                        ApiErrorCodes.EVENT_CURSOR_EXPIRED,
                        HttpStatus.GONE,
                        "事件游标已过期，请查询任务状态或历史消息");
            }
            if (cursor.offset() == Long.MAX_VALUE) {
                throw new ApiException(
                        ApiErrorCodes.INVALID_EVENT_CURSOR,
                        HttpStatus.BAD_REQUEST,
                        "事件游标格式非法");
            }
            if (cursor.offset() > bounds.latestOffset()) {
                throw new ApiException(
                        ApiErrorCodes.INVALID_EVENT_CURSOR,
                        HttpStatus.BAD_REQUEST,
                        "事件游标超出当前事件水位");
            }
            // Last-Event-ID 表示客户端已收到的最后一条事件，从其后一条继续读取。
            startOffset = cursor.offset() + 1L;
        } else if (run.status().isTerminal()) {
            // 未携带游标且 run 已终态：不回放历史，直接用当前末尾坐标补发终态事件。
            RunEvent terminal = terminalEvent(run);
            if (terminal == null) {
                return Flux.empty();
            }
            EventCoordinate coordinate = new EventCoordinate(partition, bounds.nextOffset());
            return Flux.just(toSse(coordinate, terminal));
        } else {
            // 未携带游标且 run 仍在执行：从分区最早可用事件开始读取，事件日志按 runId 过滤。
            startOffset = bounds.earliestOffset();
        }

        return buildStream(runId, userId, partition, startOffset, bounds);
    }

    /** 解析 run 所属分区；事件日志实现异常时不泄露底层细节。 */
    private int resolvePartition(String runId) {
        try {
            return eventLog.partitionFor(runId);
        } catch (RunEventLogUnavailableException e) {
            throw unavailable(e);
        }
    }

    /** 查询分区水位；事件日志不可用映射为 503。 */
    private EventLogBounds readBounds(int partition) {
        try {
            return eventLog.bounds(partition);
        } catch (RunEventLogUnavailableException e) {
            throw unavailable(e);
        }
    }

    /** 解析已有的续流游标；格式非法映射为 400。 */
    private static EventCoordinate parseCursor(String rawCursor) {
        try {
            return EventCoordinate.parse(rawCursor);
        } catch (IllegalArgumentException e) {
            throw new ApiException(
                    ApiErrorCodes.INVALID_EVENT_CURSOR,
                    HttpStatus.BAD_REQUEST,
                    "事件游标格式非法，应为 {partition}:{offset}");
        }
    }

    /** 构造读取 + 心跳 + 数据库终态兜底的 SSE 流。 */
    private Flux<ServerSentEvent<RunEvent>> buildStream(
            String runId, String userId, int partition, long startOffset, EventLogBounds bounds) {
        AtomicBoolean terminalEmitted = new AtomicBoolean(false);
        // 合成事件坐标需大于已读取或已存在的末尾 offset，保证客户端续流游标单调递增。
        AtomicLong lastOffset = new AtomicLong(Math.max(startOffset - 1L, bounds.latestOffset()));
        Sinks.Empty<Void> finished = Sinks.empty();

        Flux<ServerSentEvent<RunEvent>> events = Flux.defer(
                        () -> eventLog.readFrom(runId, partition, startOffset))
                // Kafka/内存日志的订阅与首次 seek 可能涉及阻塞资源创建，隔离到有界弹性线程池。
                .subscribeOn(Schedulers.boundedElastic())
                .filter(record -> record.event().runId().equals(runId))
                .filter(record -> shouldDeliver(record, terminalEmitted))
                .takeUntil(record -> record.event().isTerminal())
                .doOnNext(record -> lastOffset.accumulateAndGet(
                        record.coordinate().offset(), Math::max))
                .map(record -> toSse(record.coordinate(), record.event()))
                .onErrorResume(error -> handleStreamError(
                        runId, partition, error, lastOffset, terminalEmitted));

        Flux<ServerSentEvent<RunEvent>> idleFallback =
                buildIdleFallback(runId, userId, partition, lastOffset, terminalEmitted);

        Flux<ServerSentEvent<RunEvent>> main = Flux.merge(events, idleFallback)
                .takeUntil(RunSseService::isTerminalSse)
                .doFinally(signal -> finished.tryEmitEmpty());

        Duration heartbeat = properties.getSseHeartbeat();
        if (heartbeat == null || heartbeat.isZero() || heartbeat.isNegative()) {
            return main;
        }
        Flux<ServerSentEvent<RunEvent>> heartbeats = Flux.interval(heartbeat)
                .filter(tick -> !terminalEmitted.get())
                .map(tick -> heartbeatSse())
                .takeUntilOther(finished.asMono());
        return Flux.merge(main, heartbeats);
    }

    /** 终态事件只允许一条，且终态事件到达后丢弃后续事件。 */
    private static boolean shouldDeliver(
            RunEventRecord record, AtomicBoolean terminalEmitted) {
        if (terminalEmitted.get()) {
            return false;
        }
        if (record.event().isTerminal()) {
            return terminalEmitted.compareAndSet(false, true);
        }
        return true;
    }

    /** 按配置周期检查数据库终态；数据库已终态但事件流未收到终态事件时补发合成事件。 */
    private Flux<ServerSentEvent<RunEvent>> buildIdleFallback(
            String runId,
            String userId,
            int partition,
            AtomicLong lastOffset,
            AtomicBoolean terminalEmitted) {
        Duration interval = properties.getSseIdleDbCheck();
        if (interval == null || interval.isZero() || interval.isNegative()) {
            return Flux.empty();
        }
        return Flux.interval(interval)
                .concatMap(tick -> Mono.fromCallable(() -> checkTerminalInDatabase(
                                runId, userId, partition, lastOffset, terminalEmitted))
                        .subscribeOn(Schedulers.boundedElastic())
                        .onErrorResume(error -> {
                            log.warn("[sse] 数据库终态兜底检查失败：runId={}，error={}",
                                    runId, error.getClass().getSimpleName());
                            return Mono.empty();
                        }))
                .filter(Objects::nonNull)
                .take(1);
    }

    /** 查询数据库 run 状态；仅当首次确认数据库终态时返回合成终态 SSE。 */
    private ServerSentEvent<RunEvent> checkTerminalInDatabase(
            String runId,
            String userId,
            int partition,
            AtomicLong lastOffset,
            AtomicBoolean terminalEmitted) {
        if (terminalEmitted.get()) {
            return null;
        }
        AgentRunRecord latest = chatRunService.getRun(runId, userId);
        if (!latest.status().isTerminal()) {
            return null;
        }
        if (!terminalEmitted.compareAndSet(false, true)) {
            return null;
        }
        RunEvent terminal = terminalEvent(latest);
        if (terminal == null) {
            return null;
        }
        EventCoordinate coordinate = new EventCoordinate(partition, lastOffset.incrementAndGet());
        log.info("[sse] 数据库已终态但事件流未收到终态事件，补发合成终态：runId={}，status={}",
                runId, latest.status());
        return toSse(coordinate, terminal);
    }

    /** 事件流开始后的读取异常：转为 run_failed 事件结束，不暴露底层异常。 */
    private Flux<ServerSentEvent<RunEvent>> handleStreamError(
            String runId,
            int partition,
            Throwable error,
            AtomicLong lastOffset,
            AtomicBoolean terminalEmitted) {
        log.warn("[sse] 事件读取异常，转为 run_failed 结束：runId={}，partition={}，error={}",
                runId, partition, error.getClass().getSimpleName());
        if (!terminalEmitted.compareAndSet(false, true)) {
            return Flux.empty();
        }
        RunEvent failed = RunEvent.failed(
                runId, STREAM_UNAVAILABLE_CODE, STREAM_UNAVAILABLE_MESSAGE);
        EventCoordinate coordinate = new EventCoordinate(partition, lastOffset.incrementAndGet());
        return Flux.just(toSse(coordinate, failed));
    }

    /** 根据数据库终态构造合成终态事件；活跃态返回 {@code null}。 */
    private static RunEvent terminalEvent(AgentRunRecord run) {
        RunStatus status = run.status();
        if (status == RunStatus.COMPLETED) {
            return RunEvent.completed(
                    run.runId(), status.name(), run.usageJson(), run.outputMessageId());
        }
        if (status == RunStatus.FAILED) {
            String code = hasText(run.errorCode()) ? run.errorCode() : "RUNTIME_ERROR";
            String message = hasText(run.errorMessage()) ? run.errorMessage() : "任务执行失败";
            return RunEvent.failed(run.runId(), code, message);
        }
        if (status == RunStatus.CANCELLED) {
            return RunEvent.cancelled(run.runId(), "用户取消");
        }
        return null;
    }

    /** 把事件记录转换为携带稳定 id/event/data 的 SSE 帧。 */
    private static ServerSentEvent<RunEvent> toSse(EventCoordinate coordinate, RunEvent event) {
        return ServerSentEvent.<RunEvent>builder()
                .id(coordinate.format())
                .event(event.type().wireName())
                .data(event)
                .build();
    }

    /** 心跳帧：仅 SSE 注释，无 id 与 data。 */
    private static ServerSentEvent<RunEvent> heartbeatSse() {
        return ServerSentEvent.<RunEvent>builder()
                .comment(HEARTBEAT_COMMENT)
                .build();
    }

    /** 判断 SSE 帧是否携带终态事件。 */
    private static boolean isTerminalSse(ServerSentEvent<RunEvent> sse) {
        RunEvent data = sse.data();
        return data != null && data.type().isTerminal();
    }

    /** 构造事件日志不可用异常。 */
    private static ApiException unavailable(Throwable cause) {
        log.warn("[sse] 事件日志不可用：error={}", cause.getClass().getSimpleName());
        return new ApiException(
                ApiErrorCodes.RUNTIME_UNAVAILABLE,
                HttpStatus.SERVICE_UNAVAILABLE,
                "事件日志暂不可用，请稍后重试",
                cause);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
