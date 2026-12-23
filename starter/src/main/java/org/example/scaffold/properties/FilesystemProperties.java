package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 工作区文件系统与沙箱配置，绑定 {@code demo.agent.filesystem.*}。
 *
 * <p>统一描述本地、远程共享存储与多种沙箱后端；旧配置 {@code demo.agent.sandbox-enabled}
 * 仍保留兼容（为 true 且本配置未显式选择非 local 模式时使用 Docker）。隔离维度默认 USER，
 * 保证多租户运行时文件按用户分桶。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.filesystem")
public class FilesystemProperties {

    /** 文件系统模式：local / docker / kubernetes / e2b / daytona / agentrun / remote。 */
    @NotBlank
    @Pattern(regexp = "local|docker|kubernetes|e2b|daytona|agentrun|remote",
            message = "demo.agent.filesystem.mode 仅支持 local/docker/kubernetes/e2b/daytona/agentrun/remote")
    private String mode = "local";

    /** 工作区隔离维度：SESSION / USER / AGENT / GLOBAL，默认 USER。 */
    @Pattern(regexp = "SESSION|USER|AGENT|GLOBAL",
            message = "demo.agent.filesystem.isolation-scope 仅支持 SESSION/USER/AGENT/GLOBAL")
    private String isolationScope = "USER";

    /** 沙箱内工作区根目录。 */
    @NotBlank
    private String workspaceRoot = "/workspace";

    /** Docker 沙箱配置。 */
    private Docker docker = new Docker();

    /** Kubernetes 沙箱配置。 */
    private Kubernetes kubernetes = new Kubernetes();

    /** E2B 沙箱配置。 */
    private E2b e2b = new E2b();

    /** Daytona 沙箱配置。 */
    private Daytona daytona = new Daytona();

    /** AgentRun 沙箱配置。 */
    private AgentRun agentrun = new AgentRun();

    /** Docker 后端配置。 */
    @Data
    public static class Docker {
        /** 镜像名称。 */
        @NotBlank
        private String image = "ubuntu:24.04";
        /** 内存上限（字节）。 */
        @Min(1)
        private long memorySizeBytes = 512L * 1024 * 1024;
        /** CPU 核数。 */
        @Min(1)
        private long cpuCount = 2;
        /** Docker 网络，可为空。 */
        private String network = "";
        /** 暴露端口。 */
        private List<Integer> exposedPorts = new ArrayList<>();
        /** 容器环境变量；可能包含敏感值，不参与 toString。 */
        @ToString.Exclude
        private Map<String, String> environment = new LinkedHashMap<>();
    }

    /** Kubernetes（agent-sandbox）配置。 */
    @Data
    public static class Kubernetes {
        /** 命名空间。 */
        private String namespace = "default";
        /** SandboxWarmPool 名称。 */
        private String warmPoolName = "";
        /** 直接访问的运行时 API 地址，可为空。 */
        private String apiUrl = "";
        /** Gateway 名称，可为空。 */
        private String gatewayName = "";
        /** Gateway 命名空间，可为空。 */
        private String gatewayNamespace = "";
        /** Gateway 协议，可为空。 */
        private String gatewayScheme = "";
        /** 运行时 HTTP API 端口。 */
        @Min(1)
        private int serverPort = 8888;
        /** 文件 API 基准目录。 */
        private String fileApiBaseDir = "/workspace";
    }

    /** E2B 配置。 */
    @Data
    public static class E2b {
        /** API Key；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String apiKey = "";
        /** 自定义 API 地址，可为空。 */
        private String apiBaseUrl = "";
        /** 自定义域名，可为空。 */
        private String domain = "";
        /** 沙箱模板 ID。 */
        private String templateId = "";
        /** 沙箱空闲超时（秒）。 */
        @Min(1)
        private int sandboxTimeoutSeconds = 300;
        /** 运行用户，可为空。 */
        private String runUser = "";
    }

    /** Daytona 配置。 */
    @Data
    public static class Daytona {
        /** API Key；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String apiKey = "";
        /** 控制面地址。 */
        private String controlPlaneBaseUrl = "https://api.daytona.io";
        /** Toolbox 地址，可为空。 */
        private String toolboxBaseUrl = "";
        /** 镜像名称。 */
        private String image = "python:3.12-slim";
        /** 快照 ID，可为空。 */
        private String snapshotId = "";
        /** CPU 核数。 */
        @Min(1)
        private int cpu = 2;
        /** 内存（GiB）。 */
        @Min(1)
        private int memory = 4;
        /** 磁盘（GiB）。 */
        @Min(1)
        private int disk = 10;
    }

    /** 阿里云 AgentRun 配置。 */
    @Data
    public static class AgentRun {
        /** API Key；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String apiKey = "";
        /** 阿里云账号 ID。 */
        private String accountId = "";
        /** 地域，例如 {@code cn-hangzhou}。 */
        private String region = "cn-hangzhou";
        /** 模板名称。 */
        private String templateName = "python3.12";
        /** 数据面地址，可为空。 */
        private String dataPlaneBaseUrl = "";
        /** 沙箱空闲超时（秒）。 */
        @Min(1)
        private int sandboxIdleTimeoutSeconds = 600;
        /** MCP 服务地址，可为空。 */
        private String mcpServerUrl = "";
        /** MCP 端点，可为空。 */
        private String mcpEndpoint = "";
    }
}
