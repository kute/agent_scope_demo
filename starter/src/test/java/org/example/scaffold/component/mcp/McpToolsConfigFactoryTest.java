package org.example.scaffold.component.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.harness.agent.tools.McpServerConfig;
import io.agentscope.harness.agent.tools.ToolsConfig;
import java.util.List;
import java.util.Map;
import org.example.scaffold.properties.McpProperties;
import org.junit.jupiter.api.Test;

/** MCP 配置转换测试：transport 归一化、字段映射与非法配置快速失败。 */
class McpToolsConfigFactoryTest {

    @Test
    void shouldConvertServersAndNormalizeTransport() {
        McpProperties properties = new McpProperties();
        properties.setAllow(List.of("read_file", "mcp__demo__echo"));
        properties.setDeny(List.of("write_file"));
        properties.setStrictAllow(true);
        properties.setDefaultToolsEnabled(false);

        McpProperties.Server http = new McpProperties.Server();
        http.setTransport("streamableHttp");
        http.setUrl("https://mcp.example.com/mcp");
        http.setHeaders(Map.of("Authorization", "Bearer token"));
        http.setEnableTools(List.of("echo"));
        http.setRequired(true);

        McpProperties.Server stdio = new McpProperties.Server();
        stdio.setTransport("STDIO");
        stdio.setCommand("python");
        stdio.setArgs(List.of("server.py"));
        stdio.setEnv(Map.of("PYTHONUNBUFFERED", "1"));
        stdio.setPrefixToolNames(false);

        properties.setServers(Map.of("remote", http, "local", stdio));

        ToolsConfig config = McpToolsConfigFactory.build(properties);

        assertEquals(List.of("read_file", "mcp__demo__echo"), config.getAllow());
        assertEquals(List.of("write_file"), config.getDeny());
        assertTrue(config.isStrictAllow());
        assertFalse(config.isDefaultToolsEnabled());
        assertEquals(2, config.getMcpServers().size());

        McpServerConfig remote = config.getMcpServers().get("remote");
        assertEquals("streamable-http", remote.getTransport());
        assertEquals("https://mcp.example.com/mcp", remote.getUrl());
        assertEquals("Bearer token", remote.getHeaders().get("Authorization"));
        assertEquals(List.of("echo"), remote.getEnableTools());
        assertTrue(remote.isRequired());

        McpServerConfig local = config.getMcpServers().get("local");
        assertEquals("stdio", local.getTransport());
        assertEquals("python", local.getCommand());
        assertEquals(List.of("server.py"), local.getArgs());
        assertEquals("1", local.getEnv().get("PYTHONUNBUFFERED"));
        assertFalse(local.isPrefixToolNames());
    }

    @Test
    void shouldFailFastOnInvalidTransportOrMissingEndpoint() {
        McpProperties badTransport = new McpProperties();
        McpProperties.Server unknown = new McpProperties.Server();
        unknown.setTransport("websocket");
        unknown.setUrl("ws://example.com");
        badTransport.setServers(Map.of("bad", unknown));
        assertThrows(IllegalArgumentException.class, () -> McpToolsConfigFactory.build(badTransport));

        McpProperties missingCommand = new McpProperties();
        McpProperties.Server stdio = new McpProperties.Server();
        stdio.setTransport("stdio");
        missingCommand.setServers(Map.of("local", stdio));
        assertThrows(IllegalArgumentException.class, () -> McpToolsConfigFactory.build(missingCommand));

        McpProperties missingUrl = new McpProperties();
        McpProperties.Server sse = new McpProperties.Server();
        sse.setTransport("sse");
        missingUrl.setServers(Map.of("remote", sse));
        assertThrows(IllegalArgumentException.class, () -> McpToolsConfigFactory.build(missingUrl));
    }

    @Test
    void shouldReturnLoggingListenerThatIgnoresNull() {
        var listener = McpToolsConfigFactory.loggingListener();
        listener.onCompleted(null);
        listener.onCompleted(io.agentscope.harness.agent.tools.McpServerRegistrationResult
                .success("demo", "stdio"));
        listener.onCompleted(io.agentscope.harness.agent.tools.McpServerRegistrationResult
                .failed("bad", "sse", new IllegalStateException("boom")));
    }
}
