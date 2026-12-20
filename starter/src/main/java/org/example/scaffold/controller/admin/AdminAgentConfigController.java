package org.example.scaffold.controller.admin;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.AdminConfigService;
import org.example.scaffold.admin.AdminRegistryService;
import org.example.scaffold.controller.admin.dto.AdminAgentConfigRequest;
import org.example.scaffold.controller.admin.dto.AdminAgentConfigResponse;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.CompactionProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 管理后台 Agent 运行时配置接口：系统提示词、压缩策略、工具与技能启停。
 *
 * <p>保存后的覆盖项在**下一次 run 创建 Agent 时**读取生效，无需重启应用。
 */
@RestController
@RequestMapping("/api/admin/agent/config")
@Slf4j
public class AdminAgentConfigController {

    private final AdminConfigService configService;
    private final AdminRegistryService registryService;
    private final AgentProperties agentProperties;
    private final CompactionProperties compactionProperties;

    /**
     * 创建配置控制器。
     *
     * @param configService        管理配置服务
     * @param registryService      工具与技能注册表
     * @param agentProperties      Agent 配置（默认值来源）
     * @param compactionProperties 压缩配置（默认值来源）
     */
    public AdminAgentConfigController(
            AdminConfigService configService,
            AdminRegistryService registryService,
            AgentProperties agentProperties,
            CompactionProperties compactionProperties) {
        this.configService = configService;
        this.registryService = registryService;
        this.agentProperties = agentProperties;
        this.compactionProperties = compactionProperties;
    }

    /** 查询当前生效配置与可调项。 */
    @GetMapping
    public Mono<AdminAgentConfigResponse> current() {
        return blocking(this::snapshot);
    }

    /** 保存覆盖项并返回最新快照；字段为 {@code null} 表示不改动。 */
    @PutMapping
    public Mono<AdminAgentConfigResponse> update(@RequestBody AdminAgentConfigRequest request) {
        return blocking(() -> {
            if (request.systemPrompt() != null) {
                configService.saveSystemPrompt(request.systemPrompt());
            }
            if (request.compactionEnabled() != null
                    || request.triggerMessages() != null
                    || request.keepMessages() != null) {
                configService.saveCompaction(
                        request.compactionEnabled(),
                        request.triggerMessages(),
                        request.keepMessages());
            }
            if (request.disabledTools() != null) {
                configService.saveDisabledTools(new LinkedHashSet<>(request.disabledTools()));
            }
            if (request.disabledSkills() != null) {
                configService.saveDisabledSkills(new LinkedHashSet<>(request.disabledSkills()));
            }
            log.info("[admin] 已更新 Agent 运行时配置");
            return snapshot();
        });
    }

    /** 组装当前配置快照。 */
    private AdminAgentConfigResponse snapshot() {
        String override = configService.systemPrompt().orElse(null);
        boolean compactionEnabled = configService.compactionEnabled()
                .orElse(agentProperties.isCompactionEnabled());
        int triggerMessages = configService.compactionTriggerMessages()
                .orElse(compactionProperties.getTriggerMessages());
        int keepMessages = configService.compactionKeepMessages()
                .orElse(compactionProperties.getKeepMessages());
        List<AdminAgentConfigResponse.Item> tools = registryService.tools().stream()
                .map(item -> new AdminAgentConfigResponse.Item(
                        item.name(), item.description(), item.enabled()))
                .toList();
        List<AdminAgentConfigResponse.Item> skills = registryService.skills().stream()
                .map(item -> new AdminAgentConfigResponse.Item(
                        item.name(), item.description(), item.enabled()))
                .toList();
        return new AdminAgentConfigResponse(
                override != null ? override : agentProperties.getSystemPrompt(),
                agentProperties.getSystemPrompt(),
                override != null,
                compactionEnabled,
                triggerMessages,
                keepMessages,
                tools,
                skills);
    }

    /** 阻塞调用调度到有界弹性线程池，避免占用 Netty 事件循环。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
