package org.example.scaffold.workspace;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 工作区准备钩子：在构建 HarnessAgent 之前由 {@code AgentConfiguration} 调用。
 *
 * <p>脚手架层只定义“构建 Agent 前准备就绪”这一时机，不关心工作区内容如何准备：
 * <ul>
 *   <li>生产环境：工作区文件（AGENTS.md / MEMORY.md / skills / subagents 等）由部署流程或配置中心提前准备，
 *       通常不需要提供本接口的 Bean；脚手架只会确保工作区目录存在；</li>
 *   <li>演示环境：{@code org.example.demo.init.DemoWorkspaceInitializer} 从 classpath 模板复制示例文件。</li>
 * </ul>
 */
@FunctionalInterface
public interface WorkspaceInitializer {

    /** 准备工作区；在工作区目录为空的场景下需自行创建目录与必要文件。 */
    void initialize(Path workspace) throws IOException;
}
