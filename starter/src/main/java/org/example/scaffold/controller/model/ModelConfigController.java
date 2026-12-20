package org.example.scaffold.controller.model;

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
 * 模型配置管理 HTTP 接口（WebFlux）。
 *
 * <p>接口列表：
 * <ul>
 *   <li>{@code GET /api/model/config}：查询当前生效配置（API Key 脱敏）；</li>
 *   <li>{@code PUT /api/model/config}：保存 / 更新默认配置并立即热切换；</li>
 *   <li>{@code DELETE /api/model/config}：删除数据库配置并回退到 {@code demo.model.*}；</li>
 *   <li>{@code POST /api/model/config/refresh}：重新读取数据库并刷新模型。</li>
 * </ul>
 *
 * <p>说明：模型配置读写与加解密是阻塞操作，统一调度到
 * {@link Schedulers#boundedElastic()}，禁止在 Netty 事件循环中执行 JDBC。
 * 参数异常与服务端异常由全局异常处理器统一转换为 {@code {code, message, traceId}}。
 * 本接口默认受 {@code demo.auth.*} 最小鉴权保护（默认关闭，生产应开启）。
 */
@RestController
@RequestMapping("/api/model/config")
@Slf4j
public class ModelConfigController {

    private final ModelConfigService modelConfigService;

    public ModelConfigController(ModelConfigService modelConfigService) {
        this.modelConfigService = modelConfigService;
        log.info("[model] 模型配置 HTTP 接口初始化完成：path=/api/model/config");
    }

    /** 查询当前生效模型配置（脱敏）。 */
    @GetMapping
    public Mono<ModelConfigResponse> current() {
        return blocking(() -> {
            ModelConfigResponse response =
                    ModelConfigResponse.from(modelConfigService.currentConfig());
            log.info(
                    "[model] HTTP 查询当前配置：active={}，source={}，provider={}，modelName={}",
                    response.active(),
                    response.source(),
                    response.provider(),
                    response.modelName());
            return response;
        });
    }

    /** 保存默认配置并热切换；API Key 明文只在此请求体中出现，落库前会加密。 */
    @PutMapping
    public Mono<ModelConfigResponse> update(@RequestBody ModelConfigInput input) {
        log.info("[model] HTTP 保存模型配置请求：{}", input);
        return blocking(() -> ModelConfigResponse.from(modelConfigService.saveConfig(input)));
    }

    /** 删除数据库默认配置并回退兜底配置。 */
    @DeleteMapping
    public Mono<ModelConfigResponse> clear() {
        log.info("[model] HTTP 清除数据库模型配置并回退兜底配置");
        return blocking(() -> ModelConfigResponse.from(modelConfigService.clearConfig()));
    }

    /**
     * 外部直接改库后触发当前节点刷新；新配置构建成功才替换当前模型。
     *
     * <p>多节点部署时，数据库变更成功后应另行发布配置变更消息；其他节点消费消息后各自调用
     * {@link ModelConfigService#refresh()} 重建本节点客户端。消息只携带配置标识与变更时间，
     * 不传输 {@code Model}、API Key 或密文。当前实现尚未接入 MQ。
     */
    @PostMapping("/refresh")
    public Mono<ModelConfigResponse> refresh() {
        log.info("[model] HTTP 触发当前节点模型配置刷新");
        return blocking(() -> {
            modelConfigService.refresh();
            return ModelConfigResponse.from(modelConfigService.currentConfig());
        });
    }

    /** 把阻塞的 JDBC/加解密调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
