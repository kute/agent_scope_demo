package org.example.scaffold.controller.admin;

import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.CustomRegistryService;
import org.example.scaffold.admin.CustomToolDefinition;
import org.example.scaffold.controller.admin.dto.CustomToolRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 管理后台自定义工具接口：数据库中 HTTP 型工具的增删改查。
 *
 * <p>保存后下一次 run 创建 Agent 时读取生效，无需重启应用。
 */
@RestController
@RequestMapping("/api/admin/custom-tools")
@Slf4j
public class AdminCustomToolController {

    private final CustomRegistryService registryService;

    /**
     * 创建控制器。
     *
     * @param registryService 自定义资源服务
     */
    public AdminCustomToolController(CustomRegistryService registryService) {
        this.registryService = registryService;
    }

    /** 列出全部自定义工具（含未启用）。 */
    @GetMapping
    public Mono<List<CustomToolDefinition>> list() {
        return blocking(registryService::tools);
    }

    /** 新增自定义工具；名称已存在时返回 400。 */
    @PostMapping
    public Mono<CustomToolDefinition> create(@RequestBody CustomToolRequest request) {
        return blocking(() -> {
            if (registryService.tool(request.name()).isPresent()) {
                throw new IllegalArgumentException("自定义工具已存在，请使用更新接口: " + request.name());
            }
            return registryService.saveTool(toDefinition(request.name(), request));
        });
    }

    /** 更新自定义工具；名称以路径参数为准。 */
    @PutMapping("/{name}")
    public Mono<CustomToolDefinition> update(
            @PathVariable String name, @RequestBody CustomToolRequest request) {
        return blocking(() -> registryService.saveTool(toDefinition(name, request)));
    }

    /** 删除自定义工具。 */
    @DeleteMapping("/{name}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable String name) {
        return blocking(() -> registryService.deleteTool(name)
                ? ResponseEntity.noContent().<Void>build()
                : ResponseEntity.status(HttpStatus.NOT_FOUND).<Void>build());
    }

    private static CustomToolDefinition toDefinition(String name, CustomToolRequest request) {
        return new CustomToolDefinition(
                name,
                request.description(),
                request.parameters(),
                request.httpMethod(),
                request.urlTemplate(),
                request.headers(),
                request.timeoutMs() == null ? 10_000 : request.timeoutMs(),
                request.enabled() == null || request.enabled(),
                0L);
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
