package org.example.config;

import io.agentscope.core.permission.PermissionMode;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Agent 核心配置，绑定 {@code application.yml} 中的 {@code demo.agent.*}。
 *
 * <p>交给 Spring 管理配置的好处：
 * <ul>
 *   <li>支持 {@code application.yml}、环境变量、命令行参数等多来源覆盖；</li>
 *   <li>类型安全 + JSR-380 校验（{@code @Validated}），启动即发现错误配置；</li>
 *   <li>业务 Bean（模型、工具、Agent、Runner）统一通过构造器/方法参数注入，不散落 {@code System.getenv}。</li>
 * </ul>
 */
@Validated
@ConfigurationProperties(prefix = "demo.agent")
public class AgentProperties {

    /** Agent 名称。 */
    @NotBlank
    private String name = "score-demo-agent";

    /** Agent 唯一标识。 */
    @NotBlank
    private String agentId = "score-demo-agent";

    /** Agent 描述。 */
    private String description = "用于演示 AgentScope Java 2.0.5 核心组件与 Harness 能力的 Spring Boot 示例 Agent";

    /** 基础系统提示词；工作区上下文（AGENTS.md / MEMORY.md / knowledge）由 Harness 自动追加。 */
    @NotBlank
    private String systemPrompt = "你是一个基于 AgentScope Java 2.0.5 构建的演示助手。"
            + "请优先使用中文回答，必要时调用工具获取真实结果；需要用户确认的操作先说明原因。";

    /** 单轮最大 ReAct 迭代次数，防止模型陷入死循环。 */
    @Min(1)
    private int maxIters = 12;

    /** 工作区目录（Workspace）：AGENTS.md / MEMORY.md / knowledge / skills / subagents / tools.json。 */
    @NotNull
    private Path workspace = Path.of(".agentscope", "workspace");

    /** MEMORY.md 等上下文注入系统提示词时的 Token 预算。 */
    @Min(100)
    private int maxContextTokens = 8000;

    /** 初始权限模式。 */
    @NotNull
    private PermissionMode permissionMode = PermissionMode.DEFAULT;

    /** 上下文压缩开关。 */
    private boolean compactionEnabled = true;

    /** 长期记忆开关。 */
    private boolean memoryEnabled = true;

    /** 计划模式开关。 */
    private boolean planModeEnabled = true;

    /** 技能（classpath 技能仓库）开关；工作区 skills/ 无需开关，Harness 自动发现。 */
    private boolean skillsEnabled = true;

    /** 代码声明子 Agent（reviewer）开关；工作区 subagents/*.md 自动发现。 */
    private boolean subagentsEnabled = true;

    /** 是否启用 Docker 沙箱文件系统（默认 false：本地文件系统 + shell）。 */
    private boolean sandboxEnabled = false;

    /** 沙箱镜像（sandboxEnabled=true 时生效）。 */
    @NotBlank
    private String sandboxImage = "ubuntu:24.04";

    // ==================================================================================
    // Getter / Setter
    // ==================================================================================

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getAgentId() {
        return agentId;
    }

    public void setAgentId(String agentId) {
        this.agentId = agentId;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }

    public int getMaxIters() {
        return maxIters;
    }

    public void setMaxIters(int maxIters) {
        this.maxIters = maxIters;
    }

    public Path getWorkspace() {
        return workspace;
    }

    public void setWorkspace(Path workspace) {
        this.workspace = workspace;
    }

    public int getMaxContextTokens() {
        return maxContextTokens;
    }

    public void setMaxContextTokens(int maxContextTokens) {
        this.maxContextTokens = maxContextTokens;
    }

    public PermissionMode getPermissionMode() {
        return permissionMode;
    }

    public void setPermissionMode(PermissionMode permissionMode) {
        this.permissionMode = permissionMode;
    }

    public boolean isCompactionEnabled() {
        return compactionEnabled;
    }

    public void setCompactionEnabled(boolean compactionEnabled) {
        this.compactionEnabled = compactionEnabled;
    }

    public boolean isMemoryEnabled() {
        return memoryEnabled;
    }

    public void setMemoryEnabled(boolean memoryEnabled) {
        this.memoryEnabled = memoryEnabled;
    }

    public boolean isPlanModeEnabled() {
        return planModeEnabled;
    }

    public void setPlanModeEnabled(boolean planModeEnabled) {
        this.planModeEnabled = planModeEnabled;
    }

    public boolean isSkillsEnabled() {
        return skillsEnabled;
    }

    public void setSkillsEnabled(boolean skillsEnabled) {
        this.skillsEnabled = skillsEnabled;
    }

    public boolean isSubagentsEnabled() {
        return subagentsEnabled;
    }

    public void setSubagentsEnabled(boolean subagentsEnabled) {
        this.subagentsEnabled = subagentsEnabled;
    }

    public boolean isSandboxEnabled() {
        return sandboxEnabled;
    }

    public void setSandboxEnabled(boolean sandboxEnabled) {
        this.sandboxEnabled = sandboxEnabled;
    }

    public String getSandboxImage() {
        return sandboxImage;
    }

    public void setSandboxImage(String sandboxImage) {
        this.sandboxImage = sandboxImage;
    }
}
