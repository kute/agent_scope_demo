package org.example.demo.init;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.workspace.WorkspaceInitializer;
import org.springframework.stereotype.Component;

/**
 * 演示初始化：把 classpath 中的 {@code workspace-template/} 模板复制到本地工作区。
 *
 * <p>该 Bean 属于演示层，用于快速准备一套可运行的示例工作区；生产环境的工作区文件应由部署流程或配置中心
 * 提前准备完备（已存在的文件不会被覆盖）。
 *
 * <p>HarnessAgent 把工作区当作 Agent 定义与演化的唯一事实来源：
 * <ul>
 *   <li>{@code AGENTS.md}：人设与行为准则，完整注入系统提示词；</li>
 *   <li>{@code MEMORY.md}：长期记忆，按预算注入系统提示词；</li>
 *   <li>{@code knowledge/KNOWLEDGE.md}：领域知识入口，完整注入；同目录其他文件只列目录；</li>
 *   <li>{@code skills/<name>/SKILL.md}：工作区级技能，自动发现；</li>
 *   <li>{@code subagents/<id>.md}：工作区级子 Agent，文件名即 agent_id；</li>
 *   <li>{@code tools.json}：工具白名单 / 黑名单 / MCP 声明。</li>
 * </ul>
 */
@Slf4j
@Component
public class DemoWorkspaceInitializer implements WorkspaceInitializer {

    /** 从模板复制到工作区的相对路径清单。 */
    private static final List<String> TEMPLATE_FILES = List.of(
            "AGENTS.md",
            "MEMORY.md",
            "knowledge/KNOWLEDGE.md",
            "knowledge/components.md",
            "skills/weekly-report/SKILL.md",
            "subagents/researcher.md",
            "tools.json");

    /**
     * 演示初始化在容器启动时即执行一次（即使离线模式未创建 Agent，也能看到完整工作区）；
     * 之后 Agent 构建前通过 {@link WorkspaceInitializer#initialize(Path)} 再次调用时，已存在的文件不会覆盖。
     */
    public DemoWorkspaceInitializer(AgentProperties properties) throws IOException {
        // 读取 Spring 绑定的 demo.agent.workspace（默认 .agentscope/workspace），转为绝对路径并规范化。
        // 构造阶段直接初始化：即使未配置 API Key、HarnessAgent 未创建，也能在离线说明模式看到完整工作区。
        initialize(properties.getWorkspace().toAbsolutePath().normalize());
    }

    @Override
    public void initialize(Path workspace) throws IOException {
        // 先确保工作区根目录存在；HarnessAgent 构建时会以该目录作为工作区（AGENTS.md / 记忆 / 技能等的事实来源）。
        Files.createDirectories(workspace);
        // 笔记目录：自定义工具 save_note / delete_note 的读写位置（演示 1 会验证保存与删除笔记）。
        Files.createDirectories(workspace.resolve("notes"));
        // 计划目录：Plan Mode 下模型通过 plan_write 写入 plans/PLAN.md（演示 4 会检查该文件是否生成）。
        Files.createDirectories(workspace.resolve("plans"));

        ClassLoader cl = DemoWorkspaceInitializer.class.getClassLoader();
        for (String relative : TEMPLATE_FILES) {
            Path target = workspace.resolve(relative);
            // 已存在的文件不覆盖：重复启动保持幂等，也允许运行期由 Agent 演化工作区文件（如 MEMORY.md）。
            if (Files.exists(target)) {
                continue;
            }
            String resource = "workspace-template/" + relative;
            // 从 classpath 模板复制示例工作区文件（AGENTS.md、MEMORY.md、知识、技能、子 Agent、tools.json）。
            try (InputStream in = cl.getResourceAsStream(resource)) {
                if (in == null) {
                    log.error("[workspace] 未找到模板资源: {}", resource);
                    continue;
                }
                Files.createDirectories(target.getParent());
                // 复制模板内容到工作区，供 HarnessAgent 加载人设、长期记忆入口、技能与子 Agent 声明。
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                log.info("[workspace] 已初始化文件: {}", workspace.relativize(target));
            }
        }
    }
}
