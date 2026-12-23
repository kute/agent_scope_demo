package org.example.scaffold.component.mcp;

import io.agentscope.harness.agent.tools.McpServerConfig;
import io.agentscope.harness.agent.tools.McpServerRegistrationListener;
import io.agentscope.harness.agent.tools.McpServerRegistrationResult;
import io.agentscope.harness.agent.tools.ToolsConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.McpProperties;

/**
 * MCP 配置转换工厂：把 {@code demo.agent.mcp.*} 转换为官方 {@link ToolsConfig}。
 *
 * <p>只负责配置映射与启动期静态校验，MCP 连接、工具注册与关闭由 Harness 的
 * {@code ToolsConfig} 在 Agent 构建时统一管理；这里的实例不可变、可跨 Agent 复用。
 */
@Slf4j
public final class McpToolsConfigFactory {

    private McpToolsConfigFactory() {
    }

    /**
     * 构建官方工具配置。
     *
     * @param properties MCP 配置
     * @return ToolsConfig
     * @throws IllegalArgumentException 配置非法时快速失败
     */
    public static ToolsConfig build(McpProperties properties) {
        ToolsConfig config = new ToolsConfig();
        config.setAllow(properties.getAllow() == null ? List.of() : List.copyOf(properties.getAllow()));
        config.setDeny(properties.getDeny() == null ? List.of() : List.copyOf(properties.getDeny()));
        config.setStrictAllow(properties.isStrictAllow());
        config.setDefaultToolsEnabled(properties.isDefaultToolsEnabled());
        Map<String, McpServerConfig> servers = new LinkedHashMap<>();
        if (properties.getServers() != null) {
            for (Map.Entry<String, McpProperties.Server> entry : properties.getServers().entrySet()) {
                String name = entry.getKey();
                if (name == null || name.isBlank()) {
                    throw new IllegalArgumentException("MCP 服务名不能为空");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("MCP 服务配置不能为空：" + name);
                }
                servers.put(name.trim(), toServerConfig(name, entry.getValue()));
            }
        }
        config.setMcpServers(servers);
        return config;
    }

    /** 校验并转换单个 MCP 服务配置。 */
    private static McpServerConfig toServerConfig(String name, McpProperties.Server source) {
        String transport = normalizeTransport(name, source.getTransport());
        McpServerConfig target = new McpServerConfig();
        target.setTransport(transport);
        target.setCommand(source.getCommand());
        target.setArgs(source.getArgs() == null ? List.of() : List.copyOf(source.getArgs()));
        target.setEnv(source.getEnv() == null ? Map.of() : Map.copyOf(source.getEnv()));
        target.setUrl(source.getUrl());
        target.setHeaders(source.getHeaders() == null ? Map.of() : Map.copyOf(source.getHeaders()));
        target.setQueryParams(
                source.getQueryParams() == null ? Map.of() : Map.copyOf(source.getQueryParams()));
        target.setEnableTools(
                source.getEnableTools() == null ? List.of() : List.copyOf(source.getEnableTools()));
        target.setDisableTools(
                source.getDisableTools() == null ? List.of() : List.copyOf(source.getDisableTools()));
        target.setTimeout(source.getTimeout());
        target.setInitializationTimeout(source.getInitializationTimeout());
        target.setDefaultToolsEnabled(source.isDefaultToolsEnabled());
        target.setPrefixToolNames(source.isPrefixToolNames());
        target.setRequired(source.isRequired());
        if ("stdio".equals(transport)) {
            if (isBlank(source.getCommand())) {
                throw new IllegalArgumentException("MCP 服务 " + name + " 使用 stdio 时必须配置 command");
            }
        } else if (isBlank(source.getUrl())) {
            throw new IllegalArgumentException("MCP 服务 " + name + " 使用 " + transport + " 时必须配置 url");
        }
        return target;
    }

    /** 归一化 transport：兼容 streamableHttp / streamable-http / http / sse / stdio。 */
    private static String normalizeTransport(String name, String raw) {
        if (isBlank(raw)) {
            throw new IllegalArgumentException("MCP 服务 " + name + " 的 transport 不能为空");
        }
        String value = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (value) {
            case "stdio" -> "stdio";
            case "sse" -> "sse";
            case "http", "streamable-http", "streamablehttp" -> "streamable-http";
            default -> throw new IllegalArgumentException(
                    "MCP 服务 " + name + " 的 transport 不支持：" + raw
                            + "（仅支持 stdio / sse / streamable-http）");
        };
    }

    /**
     * 构建 MCP 注册监听器：只记录服务名、传输方式与状态，不打印任何凭据。
     *
     * @return 监听器
     */
    public static McpServerRegistrationListener loggingListener() {
        return result -> {
            if (result == null) {
                return;
            }
            if (result.status() == McpServerRegistrationResult.Status.FAILED) {
                log.warn("[mcp] 服务注册失败：server={}，transport={}，error={}",
                        result.serverName(), result.transport(),
                        result.cause() == null ? "unknown" : result.cause().getClass().getSimpleName());
            } else {
                log.info("[mcp] 服务注册完成：server={}，transport={}，status={}",
                        result.serverName(), result.transport(), result.status());
            }
        };
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
