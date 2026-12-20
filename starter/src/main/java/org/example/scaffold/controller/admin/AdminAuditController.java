package org.example.scaffold.controller.admin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.controller.admin.dto.AdminAuditResponse;
import org.example.scaffold.properties.AdminProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 管理后台审计日志接口：直接读取应用日志文件（不落库）。
 *
 * <p>日志文件由 log4j2 的 {@code FILE} appender 写入，默认路径 {@code logs/agent.log}，
 * 可通过 {@code demo.admin.audit-log-file} 覆盖。接口按行倒序取最近 N 行，并支持关键字过滤。
 */
@RestController
@RequestMapping("/api/admin/audit")
@Slf4j
public class AdminAuditController {

    private final AdminProperties properties;

    /**
     * 创建审计日志控制器。
     *
     * @param properties 管理后台配置
     */
    public AdminAuditController(AdminProperties properties) {
        this.properties = properties;
    }

    /** 读取最近的日志行；{@code keyword} 非空时只返回包含该关键字的行。 */
    @GetMapping("/logs")
    public Mono<AdminAuditResponse> logs(
            @RequestParam(value = "lines", defaultValue = "200") int lines,
            @RequestParam(value = "keyword", required = false) String keyword) {
        int limit = Math.min(Math.max(lines, 1), Math.max(1, properties.getAuditMaxLines()));
        return blocking(() -> read(limit, keyword));
    }

    /** 读取日志文件尾部若干行。 */
    private AdminAuditResponse read(int limit, String keyword) {
        Path path = Path.of(properties.getAuditLogFile());
        if (!Files.isRegularFile(path)) {
            return new AdminAuditResponse(path.toString(), false, List.of(), false);
        }
        Deque<String> window = new ArrayDeque<>(limit);
        boolean truncated = false;
        try (var stream = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = stream.readLine()) != null) {
                if (keyword != null && !keyword.isBlank() && !line.contains(keyword)) {
                    continue;
                }
                if (window.size() == limit) {
                    window.pollFirst();
                    truncated = true;
                }
                window.addLast(line);
            }
        } catch (IOException e) {
            log.warn("[admin] 读取审计日志失败：path={}，error={}", path, e.getClass().getSimpleName());
            return new AdminAuditResponse(path.toString(), true, List.of(), false);
        }
        return new AdminAuditResponse(path.toString(), true, new ArrayList<>(window), truncated);
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
