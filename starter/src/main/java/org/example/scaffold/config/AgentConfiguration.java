package org.example.scaffold.config;

import java.nio.file.Path;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.component.middleware.AuditLogMiddleware;
import org.example.scaffold.component.middleware.StopOnAllDeniedMiddleware;
import org.example.scaffold.component.tools.DeleteNoteTool;
import org.example.scaffold.component.tools.WorkspaceTools;
import org.example.scaffold.properties.AgentProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 基础组件装配：只声明示例工具与中间件 Bean，不直接构建 {@code HarnessAgent}。
 *
 * <p>Agent 的构建已收敛到 {@code AgentFactory}：
 * <ul>
 *   <li>模型、状态存储、工作区、压缩、记忆、技能、计划模式、文件系统等基线由 AgentFactory 负责；</li>
 *   <li>本类声明的工具与中间件 Bean 通过 {@code demo.extension.*} 的 Extension 注册进 Agent；</li>
 *   <li>新增业务工具/中间件时只需新增 Extension Bean，不需要修改本类或 AgentFactory。</li>
 * </ul>
 */
@Slf4j
@Configuration
public class AgentConfiguration {

    /**
     * 自定义工具（注解式）：依赖、时区、计算器、保存笔记。
     */
    @Bean
    public WorkspaceTools workspaceTools(AgentProperties properties) {
        Path notesRoot = properties.getWorkspace().toAbsolutePath().normalize().resolve("notes");
        return new WorkspaceTools(notesRoot);
    }

    /**
     * 自定义工具（继承 ToolBase 式）：删除笔记，带工具内置权限检查。
     */
    @Bean
    public DeleteNoteTool deleteNoteTool(AgentProperties properties) {
        Path notesRoot = properties.getWorkspace().toAbsolutePath().normalize().resolve("notes");
        return new DeleteNoteTool(notesRoot);
    }

    /**
     * 中间件：覆盖 5 个钩子的结构化审计日志与耗时统计。
     */
    @Bean
    public AuditLogMiddleware auditLogMiddleware() {
        return new AuditLogMiddleware();
    }

    /**
     * 中间件：本轮所有工具调用被用户拒绝时，立即终止 Agent 循环。
     */
    @Bean
    public StopOnAllDeniedMiddleware stopOnAllDeniedMiddleware() {
        return new StopOnAllDeniedMiddleware();
    }
}
