package org.example.scaffold.admin;

import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.ClasspathSkillRepository;
import io.agentscope.core.tool.Toolkit;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.runtime.contract.ToolExtension;

/**
 * 管理后台注册表服务：列出项目内置的工具与技能，并结合管理配置给出启用状态。
 *
 * <p>工具清单通过把全部 {@link ToolExtension} 注册进一个临时 {@link Toolkit} 后读取 schema 得到，
 * 不依赖具体扩展实现；技能清单来自 classpath 技能仓库（与 {@code AgentFactory} 使用同一来源）。
 * 数据库自定义工具与技能由 {@link CustomRegistryService} 维护，两者在本服务中只负责「内置部分」。
 */
@Slf4j
public class AdminRegistryService {

    private final List<ToolExtension> toolExtensions;
    private final AdminConfigService configService;

    /**
     * 创建注册表服务。
     *
     * @param toolExtensions 工具扩展列表
     * @param configService  管理配置服务
     */
    public AdminRegistryService(List<ToolExtension> toolExtensions, AdminConfigService configService) {
        this.toolExtensions = toolExtensions == null ? List.of() : List.copyOf(toolExtensions);
        this.configService = configService;
    }

    /**
     * 列出工具及其启用状态。
     *
     * @return 工具清单
     */
    public List<Item> tools() {
        Set<String> disabled = configService.disabledTools();
        Toolkit toolkit = new Toolkit();
        for (ToolExtension extension : toolExtensions) {
            try {
                extension.register(toolkit);
            } catch (RuntimeException e) {
                log.warn("[admin] 工具扩展注册失败：{}，error={}",
                        extension.getClass().getName(), e.getClass().getSimpleName());
            }
        }
        List<Item> items = new ArrayList<>();
        for (ToolSchema schema : toolkit.getToolSchemas()) {
            String name = schema.getName();
            items.add(new Item(name, schema.getDescription(), !disabled.contains(name)));
        }
        return items;
    }

    /**
     * 列出内置技能及其挂载状态（数据库自定义技能由 {@link CustomRegistryService} 单独维护）。
     *
     * @return 技能清单；技能仓库不可用时返回空列表
     */
    public List<Item> skills() {
        Set<String> disabled = configService.disabledSkills();
        List<Item> items = new ArrayList<>();
        try (ClasspathSkillRepository repository = new ClasspathSkillRepository("skills")) {
            for (AgentSkill skill : repository.getAllSkills()) {
                items.add(new Item(skill.getName(), skill.getDescription(), !disabled.contains(skill.getName())));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("[admin] 读取技能仓库失败：error={}", e.getClass().getSimpleName());
        }
        return items;
    }

    /**
     * 内置技能名称集合，用于标识数据库技能是否覆盖了内置技能。
     *
     * @return 技能名称集合
     */
    public Set<String> builtInSkillNames() {
        try (ClasspathSkillRepository repository = new ClasspathSkillRepository("skills")) {
            return Set.copyOf(repository.getAllSkillNames());
        } catch (IOException | RuntimeException e) {
            log.warn("[admin] 读取技能仓库失败：error={}", e.getClass().getSimpleName());
            return Set.of();
        }
    }

    /**
     * 内置工具名称集合，用于自定义工具重名校验。
     *
     * @return 工具名称集合
     */
    public Set<String> builtInToolNames() {
        Toolkit toolkit = new Toolkit();
        for (ToolExtension extension : toolExtensions) {
            try {
                extension.register(toolkit);
            } catch (RuntimeException e) {
                log.warn("[admin] 工具扩展注册失败：{}，error={}",
                        extension.getClass().getName(), e.getClass().getSimpleName());
            }
        }
        return Set.copyOf(toolkit.getToolNames());
    }

    /**
     * 注册表条目。
     *
     * @param name        名称
     * @param description 描述
     * @param enabled     是否启用
     */
    public record Item(String name, String description, boolean enabled) {
    }
}
