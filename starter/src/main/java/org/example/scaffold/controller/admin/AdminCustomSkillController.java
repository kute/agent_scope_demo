package org.example.scaffold.controller.admin;

import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.CustomRegistryService;
import org.example.scaffold.admin.CustomSkillDefinition;
import org.example.scaffold.controller.admin.dto.CustomSkillRequest;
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
 * 管理后台自定义技能接口：数据库中技能的增删改查。
 *
 * <p>与内置技能同名时，运行期以数据库版本覆盖内置版本；保存后下一次 run 生效。
 */
@RestController
@RequestMapping("/api/admin/custom-skills")
@Slf4j
public class AdminCustomSkillController {

    private final CustomRegistryService registryService;

    /**
     * 创建控制器。
     *
     * @param registryService 自定义资源服务
     */
    public AdminCustomSkillController(CustomRegistryService registryService) {
        this.registryService = registryService;
    }

    /** 列出全部自定义技能（含未启用）。 */
    @GetMapping
    public Mono<List<CustomSkillDefinition>> list() {
        return blocking(registryService::skills);
    }

    /** 新增自定义技能；名称已存在时返回 400。 */
    @PostMapping
    public Mono<CustomSkillDefinition> create(@RequestBody CustomSkillRequest request) {
        return blocking(() -> {
            if (registryService.skill(request.name()).isPresent()) {
                throw new IllegalArgumentException("自定义技能已存在，请使用更新接口: " + request.name());
            }
            return registryService.saveSkill(toDefinition(request.name(), request));
        });
    }

    /** 更新自定义技能；名称以路径参数为准。 */
    @PutMapping("/{name}")
    public Mono<CustomSkillDefinition> update(
            @PathVariable String name, @RequestBody CustomSkillRequest request) {
        return blocking(() -> registryService.saveSkill(toDefinition(name, request)));
    }

    /** 删除自定义技能。 */
    @DeleteMapping("/{name}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable String name) {
        return blocking(() -> registryService.deleteSkill(name)
                ? ResponseEntity.noContent().<Void>build()
                : ResponseEntity.status(HttpStatus.NOT_FOUND).<Void>build());
    }

    private static CustomSkillDefinition toDefinition(String name, CustomSkillRequest request) {
        return new CustomSkillDefinition(
                name,
                request.description(),
                request.content(),
                request.enabled() == null || request.enabled(),
                0L);
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
