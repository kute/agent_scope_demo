package org.example.scaffold.controller.model;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.controller.model.dto.ModelConfigResponse;
import org.example.scaffold.model.service.ModelConfigInput;
import org.example.scaffold.model.service.ModelConfigService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模型配置管理 HTTP 接口。
 *
 * <p>接口列表：
 * <ul>
 *   <li>{@code GET /api/model/config}：查询当前生效配置（API Key 脱敏）；</li>
 *   <li>{@code PUT /api/model/config}：保存 / 更新默认配置并立即热切换；</li>
 *   <li>{@code DELETE /api/model/config}：删除数据库配置并回退到 {@code demo.model.*}；</li>
 *   <li>{@code POST /api/model/config/refresh}：重新读取数据库并刷新模型。</li>
 * </ul>
 *
 * <p>说明：本接口用于内部管理 / 本地测试，生产环境应在外层接入鉴权与访问控制。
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
    public ModelConfigResponse current() {
        ModelConfigResponse response = ModelConfigResponse.from(modelConfigService.currentConfig());
        log.info(
                "[model] HTTP 查询当前配置：active={}，source={}，provider={}，modelName={}",
                response.active(),
                response.source(),
                response.provider(),
                response.modelName());
        return response;
    }

    /** 保存默认配置并热切换；API Key 明文只在此请求体中出现，落库前会加密。 */
    @PutMapping
    public ModelConfigResponse update(@RequestBody ModelConfigInput input) {
        log.info("[model] HTTP 保存模型配置请求：{}", input);
        return ModelConfigResponse.from(modelConfigService.saveConfig(input));
    }

    /** 删除数据库默认配置并回退兜底配置。 */
    @DeleteMapping
    public ModelConfigResponse clear() {
        log.info("[model] HTTP 清除数据库模型配置并回退兜底配置");
        return ModelConfigResponse.from(modelConfigService.clearConfig());
    }

    /**
     * 外部直接改库后触发当前节点刷新；新配置构建成功才替换当前模型。
     *
     * <p>多节点部署时，数据库变更成功后应另行发布配置变更消息；其他节点消费消息后各自调用
     * {@link ModelConfigService#refresh()} 重建本节点客户端。消息只携带配置标识与变更时间，
     * 不传输 {@code Model}、API Key 或密文。当前实现尚未接入 MQ。
     */
    @PostMapping("/refresh")
    public ModelConfigResponse refresh() {
        log.info("[model] HTTP 触发当前节点模型配置刷新");
        modelConfigService.refresh();
        return ModelConfigResponse.from(modelConfigService.currentConfig());
    }

    /** 参数校验失败统一返回 400，错误信息不包含明文 Key。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleBadRequest(IllegalArgumentException e) {
        log.warn("[model] HTTP 模型配置请求参数非法：{}", e.getMessage());
        return ResponseEntity.badRequest().body(new ApiError(e.getMessage()));
    }

    /** 服务端状态异常（如未配置加密密钥、持久化失败）统一返回 500。 */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handleStateError(IllegalStateException e) {
        log.error("[model] HTTP 模型配置服务端状态异常：{}", e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ApiError(e.getMessage()));
    }

    /** 错误响应体。 */
    public record ApiError(String error) {
    }
}
