package org.example.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 工作区初始化器（Spring Bean）：把 classpath 中的 {@code workspace-template/} 模板复制到本地工作区。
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
 *
 * <p>作为 Spring Bean 在容器启动时初始化；{@code harnessAgent} Bean 依赖本 Bean，
 * 确保工作区在构建 Agent 前已就绪。仅复制不存在的文件，避免覆盖运行期修改。
 */
@Component
public class WorkspaceInitializer {

    /** 从模板复制到工作区的相对路径清单。 */
    private static final List<String> TEMPLATE_FILES = List.of(
            "AGENTS.md",
            "MEMORY.md",
            "knowledge/KNOWLEDGE.md",
            "knowledge/components.md",
            "skills/weekly-report/SKILL.md",
            "subagents/researcher.md",
            "tools.json");

    /** 已解析为绝对路径的工作区根目录。 */
    private final Path workspace;

    public WorkspaceInitializer(AgentProperties properties) throws IOException {
        this.workspace = properties.getWorkspace().toAbsolutePath().normalize();
        initialize();
    }

    /** 返回初始化后的工作区绝对路径。 */
    public Path getWorkspace() {
        return workspace;
    }

    private void initialize() throws IOException {
        Files.createDirectories(workspace);
        // 笔记目录：自定义工具 save_note / delete_note 的读写位置。
        Files.createDirectories(workspace.resolve("notes"));
        // 计划目录：Plan Mode 下模型通过 plan_write 写入 plans/PLAN.md。
        Files.createDirectories(workspace.resolve("plans"));

        ClassLoader cl = WorkspaceInitializer.class.getClassLoader();
        for (String relative : TEMPLATE_FILES) {
            Path target = workspace.resolve(relative);
            if (Files.exists(target)) {
                continue;
            }
            String resource = "workspace-template/" + relative;
            try (InputStream in = cl.getResourceAsStream(resource)) {
                if (in == null) {
                    System.err.println("[workspace] 未找到模板资源: " + resource);
                    continue;
                }
                Files.createDirectories(target.getParent());
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("[workspace] 已初始化文件: " + workspace.relativize(target));
            }
        }
    }
}
