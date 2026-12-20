package org.example.scaffold.controller.admin;

import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.AdminQueryService;
import org.example.scaffold.controller.admin.dto.AdminPermissionItem;
import org.example.scaffold.controller.admin.dto.AdminPermissionUpdateRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 管理后台用户权限接口：查看与调整会话权限模式、权限数据。
 */
@RestController
@RequestMapping("/api/admin/permissions")
@Slf4j
public class AdminPermissionController {

    private static final int MAX_LIMIT = 200;

    private final AdminQueryService queryService;

    /**
     * 创建权限控制器。
     *
     * @param queryService 管理查询服务
     */
    public AdminPermissionController(AdminQueryService queryService) {
        this.queryService = queryService;
    }

    /** 权限状态列表。 */
    @GetMapping
    public Mono<List<AdminPermissionItem>> list(
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), MAX_LIMIT);
        return blocking(() -> queryService.permissions(safeLimit).stream()
                .map(row -> new AdminPermissionItem(
                        row.userId(), row.sessionId(), row.mode(),
                        row.permissionData(), row.updatedAt()))
                .toList());
    }

    /** 更新权限模式与权限数据；记录不存在时返回 404。 */
    @PutMapping
    public Mono<ResponseEntity<Void>> update(@RequestBody AdminPermissionUpdateRequest request) {
        return blocking(() -> {
            boolean updated = queryService.updatePermission(
                    request.userId(), request.sessionId(), request.mode(), request.permissionData());
            if (!updated) {
                return ResponseEntity.notFound().<Void>build();
            }
            log.info("[admin] 已更新权限：userId={}，sessionId={}，mode={}",
                    request.userId(), request.sessionId(), request.mode());
            return ResponseEntity.noContent().<Void>build();
        });
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
