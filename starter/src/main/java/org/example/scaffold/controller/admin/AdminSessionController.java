package org.example.scaffold.controller.admin;

import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.AdminQueryService;
import org.example.scaffold.controller.admin.dto.AdminMessageItem;
import org.example.scaffold.controller.admin.dto.AdminSessionItem;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 管理后台会话管理接口：跨用户会话列表、对话历史与删除。
 */
@RestController
@RequestMapping("/api/admin/sessions")
@Slf4j
public class AdminSessionController {

    /** 单页最大条数。 */
    private static final int MAX_LIMIT = 200;

    private final AdminQueryService queryService;

    /**
     * 创建会话管理控制器。
     *
     * @param queryService 管理查询服务
     */
    public AdminSessionController(AdminQueryService queryService) {
        this.queryService = queryService;
    }

    /** 会话列表（按最近活跃倒序）。 */
    @GetMapping
    public Mono<List<AdminSessionItem>> list(
            @RequestParam(value = "limit", defaultValue = "50") int limit,
            @RequestParam(value = "offset", defaultValue = "0") int offset) {
        int safeLimit = Math.min(Math.max(limit, 1), MAX_LIMIT);
        int safeOffset = Math.max(offset, 0);
        return blocking(() -> queryService.sessions(safeLimit, safeOffset).stream()
                .map(row -> new AdminSessionItem(
                        row.sessionId(), row.userId(), row.runCount(),
                        row.lastActiveAt(), row.activeCount()))
                .toList());
    }

    /** 指定会话的对话历史（正序）。 */
    @GetMapping("/{sessionId}/messages")
    public Mono<List<AdminMessageItem>> messages(
            @PathVariable String sessionId,
            @RequestParam(value = "limit", defaultValue = "100") int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), MAX_LIMIT);
        return blocking(() -> queryService.messages(sessionId, safeLimit).stream()
                .map(row -> new AdminMessageItem(
                        row.messageId(), row.sessionId(), row.runId(),
                        row.role(), row.content(), row.createdAt()))
                .toList());
    }

    /** 删除会话（消息与 run 记录一并清理）。 */
    @DeleteMapping("/{sessionId}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable String sessionId) {
        return blocking(() -> {
            queryService.deleteSession(sessionId);
            log.info("[admin] 已删除会话：sessionId={}", sessionId);
            return ResponseEntity.noContent().<Void>build();
        });
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
