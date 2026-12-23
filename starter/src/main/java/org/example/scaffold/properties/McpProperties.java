package org.example.scaffold.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * MCP（Model Context Protocol）工具配置，绑定 {@code demo.agent.mcp.*}。
 *
 * <p>配置会转换为官方 {@code ToolsConfig} 并交给 Harness 管理连接与工具注册；
 * 工具命名空间为 {@code mcp__{server}__{tool}}。默认关闭，示例配置见 application.yml 注释。
 * headers / env / args 可能包含凭据，不参与日志与 toString。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.mcp")
public class McpProperties {

    /** 是否启用 MCP 工具接入；关闭时沿用工作区 tools.json。 */
    private boolean enabled = false;

    /** 工具白名单；为空表示不限制（仍受 deny 约束）。 */
    private List<String> allow = new ArrayList<>();

    /** 工具黑名单。 */
    private List<String> deny = new ArrayList<>();

    /** 是否严格按白名单过滤，未在白名单中的内置工具也会被隐藏。 */
    private boolean strictAllow = false;

    /** 是否启用默认内置工具集。 */
    private boolean defaultToolsEnabled = true;

    /** MCP 服务定义，key 为服务名。 */
    @Valid
    private Map<String, Server> servers = new LinkedHashMap<>();

    /** 单个 MCP 服务配置。 */
    @Data
    public static class Server {

        /** 传输方式：{@code stdio} / {@code sse} / {@code streamable-http}。 */
        @NotBlank
        private String transport = "stdio";

        /** stdio 模式启动命令。 */
        private String command;

        /** stdio 模式命令参数；可能包含凭据，不参与 toString。 */
        @ToString.Exclude
        private List<String> args = new ArrayList<>();

        /** stdio 模式进程环境变量；可能包含凭据，不参与 toString。 */
        @ToString.Exclude
        private Map<String, String> env = new LinkedHashMap<>();

        /** SSE / Streamable HTTP 模式服务地址。 */
        private String url;

        /** HTTP 请求头；可能包含凭据，不参与 toString。 */
        @ToString.Exclude
        private Map<String, String> headers = new LinkedHashMap<>();

        /** HTTP 查询参数；可能包含凭据，不参与 toString。 */
        @ToString.Exclude
        private Map<String, String> queryParams = new LinkedHashMap<>();

        /** 仅启用的工具名称，空表示按 defaultToolsEnabled / disableTools 决定。 */
        private List<String> enableTools = new ArrayList<>();

        /** 禁用的工具名称。 */
        private List<String> disableTools = new ArrayList<>();

        /** 单次工具调用超时。 */
        private Duration timeout = Duration.ofSeconds(30);

        /** MCP 初始化超时。 */
        private Duration initializationTimeout = Duration.ofSeconds(30);

        /** 未显式配置 enableTools 时是否默认启用全部工具。 */
        private boolean defaultToolsEnabled = true;

        /** 是否为工具名加 {@code mcp__server__tool} 前缀。 */
        private boolean prefixToolNames = true;

        /** 连接失败是否导致启动失败；false 时仅记录告警并跳过该服务。 */
        private boolean required = false;
    }
}
