package org.example.scaffold.controller.admin;

import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.controller.model.dto.ModelConfigResponse;
import org.example.scaffold.model.service.ModelConfigInput;
import org.example.scaffold.model.service.ModelConfigService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 管理后台模型配置接口：与 {@code /api/model/config} 等价，但受管理后台令牌保护。
 *
 * <p>接口列表：查询、保存（立即热切换）、清除（回退 {@code demo.model.*}）、刷新。
 */
@RestController
@RequestMapping("/api/admin/model/config")
@Slf4j
public class AdminModelController {

    private final ModelConfigService modelConfigService;

    /**
     * 创建模型配置控制器。
     *
     * @param modelConfigService 模型配置服务
     */
    public AdminModelController(ModelConfigService modelConfigService) {
        this.modelConfigService = modelConfigService;
    }

    /** 查询当前生效配置（API Key 脱敏）。 */
    @GetMapping
    public Mono<ModelConfigResponse> current() {
        return blocking(() -> ModelConfigResponse.from(modelConfigService.currentConfig()));
    }

    /** 保存配置并立即热切换模型。 */
    @PutMapping
    public Mono<ModelConfigResponse> update(@RequestBody ModelConfigInput input) {
        return blocking(() -> {
            modelConfigService.saveConfig(input);
            return ModelConfigResponse.from(modelConfigService.currentConfig());
        });
    }

    /** 清除数据库配置并回退到 {@code demo.model.*}。 */
    @DeleteMapping
    public Mono<ModelConfigResponse> clear() {
        return blocking(() -> {
            modelConfigService.clearConfig();
            return ModelConfigResponse.from(modelConfigService.currentConfig());
        });
    }

    /** 重新读取数据库并刷新模型客户端。 */
    @PostMapping("/refresh")
    public Mono<ModelConfigResponse> refresh() {
        return blocking(() -> {
            modelConfigService.refresh();
            return ModelConfigResponse.from(modelConfigService.currentConfig());
        });
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
