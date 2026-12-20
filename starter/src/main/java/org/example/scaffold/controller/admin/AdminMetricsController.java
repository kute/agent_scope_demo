package org.example.scaffold.controller.admin;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.AdminQueryService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 管理后台系统指标接口：JVM 概览、Micrometer 指标与 run 统计。
 *
 * <p>Micrometer 注册表不存在时只返回 JVM 与数据库统计，接口不会失败。
 */
@RestController
@RequestMapping("/api/admin/metrics")
@Slf4j
public class AdminMetricsController {

    private final AdminQueryService queryService;
    private final ObjectProvider<MeterRegistry> registryProvider;

    /**
     * 创建指标控制器。
     *
     * @param queryService     管理查询服务
     * @param registryProvider Micrometer 注册表（可选）
     */
    public AdminMetricsController(
            AdminQueryService queryService, ObjectProvider<MeterRegistry> registryProvider) {
        this.queryService = queryService;
        this.registryProvider = registryProvider;
    }

    /** 系统指标快照。 */
    @GetMapping
    public Mono<Map<String, Object>> metrics() {
        return blocking(this::snapshot);
    }

    private Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("jvm", jvm());
        result.put("run", queryService.runStats());
        MeterRegistry registry = registryProvider.getIfAvailable();
        result.put("meters", registry == null ? List.of() : meters(registry));
        return result;
    }

    /** JVM 概览：堆内存、线程与运行时长。 */
    private Map<String, Object> jvm() {
        Runtime runtime = Runtime.getRuntime();
        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("javaVersion", System.getProperty("java.version"));
        jvm.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
        jvm.put("heapUsedBytes", runtime.totalMemory() - runtime.freeMemory());
        jvm.put("heapMaxBytes", runtime.maxMemory());
        jvm.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        return jvm;
    }

    /** Micrometer 指标列表（只保留数值型指标，便于页面展示）。 */
    private List<Map<String, Object>> meters(MeterRegistry registry) {
        List<Map<String, Object>> meters = new ArrayList<>();
        for (Meter meter : registry.getMeters()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", meter.getId().getName());
            item.put("type", meter.getId().getType().name());
            item.put("tags", tags(meter));
            item.put("value", measure(meter));
            meters.add(item);
        }
        return meters;
    }

    private Map<String, String> tags(Meter meter) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (Tag tag : meter.getId().getTags()) {
            tags.put(tag.getKey(), tag.getValue());
        }
        return tags;
    }

    /** 取指标的主数值；无法取到时返回 {@code null}。 */
    private Double measure(Meter meter) {
        if (meter instanceof io.micrometer.core.instrument.Gauge gauge) {
            return gauge.value();
        }
        if (meter instanceof io.micrometer.core.instrument.Counter counter) {
            return counter.count();
        }
        if (meter instanceof io.micrometer.core.instrument.Timer timer) {
            return (double) timer.count();
        }
        if (meter instanceof io.micrometer.core.instrument.DistributionSummary summary) {
            return (double) summary.count();
        }
        if (meter instanceof io.micrometer.core.instrument.LongTaskTimer longTaskTimer) {
            return (double) longTaskTimer.activeTasks();
        }
        if (meter instanceof io.micrometer.core.instrument.TimeGauge timeGauge) {
            return timeGauge.value();
        }
        if (meter instanceof io.micrometer.core.instrument.FunctionCounter functionCounter) {
            return functionCounter.count();
        }
        if (meter instanceof io.micrometer.core.instrument.FunctionTimer functionTimer) {
            return functionTimer.count();
        }
        return null;
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
