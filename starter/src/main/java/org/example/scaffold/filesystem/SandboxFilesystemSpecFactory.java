package org.example.scaffold.filesystem;

import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.LocalFilesystemSpec;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.workspace.LocalFsMode;
import io.agentscope.extensions.sandbox.agentrun.AgentRunFilesystemSpec;
import io.agentscope.extensions.sandbox.daytona.DaytonaFilesystemSpec;
import io.agentscope.extensions.sandbox.e2b.E2bFilesystemSpec;
import io.agentscope.extensions.sandbox.kubernetes.KubernetesFilesystemSpec;
import java.nio.file.Path;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.FilesystemProperties;

/**
 * 工作区文件系统规格工厂：按配置构建本地、远程共享存储与各沙箱后端规格。
 *
 * <p>所有模式统一应用 {@link IsolationScope}（默认 {@code USER}），实现多租户工作区分桶；
 * 旧配置 {@code demo.agent.sandbox-enabled=true} 在未显式选择其他模式时仍映射到 Docker 沙箱。
 */
@Slf4j
public class SandboxFilesystemSpecFactory {

    private final FilesystemProperties filesystem;
    private final AgentProperties agentProperties;
    private final DistributedStore distributedStore;

    /**
     * 创建文件系统规格工厂。
     *
     * @param filesystem       文件系统配置
     * @param agentProperties  Agent 配置（读取工作区与旧沙箱兼容字段）
     * @param distributedStore 分布式存储，可为空（仅 remote 模式需要）
     */
    public SandboxFilesystemSpecFactory(
            FilesystemProperties filesystem,
            AgentProperties agentProperties,
            DistributedStore distributedStore) {
        this.filesystem = filesystem;
        this.agentProperties = agentProperties;
        this.distributedStore = distributedStore;
    }

    /**
     * 校验启动期必须满足的组合，不满足时快速失败。
     */
    public void validate() {
        String mode = resolveMode();
        if ("remote".equals(mode) && distributedStore == null) {
            throw new IllegalStateException(
                    "demo.agent.filesystem.mode=remote 需要启用 agentscope.distributed.enabled=true 提供共享 BaseStore");
        }
        if ("kubernetes".equals(mode) && blank(filesystem.getKubernetes().getWarmPoolName())) {
            throw new IllegalStateException(
                    "Kubernetes 沙箱需要配置 demo.agent.filesystem.kubernetes.warm-pool-name");
        }
    }

    /**
     * 将对应文件系统规格应用到 Agent Builder。
     *
     * @param builder   HarnessAgent Builder
     * @param workspace 本地工作区目录
     */
    public void apply(HarnessAgent.Builder builder, Path workspace) {
        String mode = resolveMode();
        IsolationScope scope = IsolationScope.valueOf(filesystem.getIsolationScope());
        switch (mode) {
            case "docker" -> {
                builder.filesystem(buildDocker(scope));
                log.info("[filesystem] 模式=docker，镜像={}，isolationScope={}",
                        resolveDockerImage(), scope);
            }
            case "kubernetes" -> {
                builder.filesystem(buildKubernetes(scope));
                log.info("[filesystem] 模式=kubernetes，namespace={}，warmPool={}，isolationScope={}",
                        filesystem.getKubernetes().getNamespace(),
                        filesystem.getKubernetes().getWarmPoolName(),
                        scope);
            }
            case "e2b" -> {
                builder.filesystem(buildE2b(scope));
                log.info("[filesystem] 模式=e2b，templateId={}，isolationScope={}",
                        filesystem.getE2b().getTemplateId(), scope);
            }
            case "daytona" -> {
                builder.filesystem(buildDaytona(scope));
                log.info("[filesystem] 模式=daytona，image={}，isolationScope={}",
                        filesystem.getDaytona().getImage(), scope);
            }
            case "agentrun" -> {
                builder.filesystem(buildAgentRun(scope));
                log.info("[filesystem] 模式=agentrun，region={}，template={}，isolationScope={}",
                        filesystem.getAgentrun().getRegion(),
                        filesystem.getAgentrun().getTemplateName(),
                        scope);
            }
            case "remote" -> {
                if (distributedStore == null) {
                    throw new IllegalStateException(
                            "demo.agent.filesystem.mode=remote 需要启用分布式存储");
                }
                builder.filesystem(new RemoteFilesystemSpec().isolationScope(scope));
                log.info("[filesystem] 模式=remote，isolationScope={}", scope);
            }
            default -> {
                builder.filesystem(buildLocal(scope, workspace));
                log.info("[filesystem] 模式=local，workspace={}，isolationScope={}", workspace, scope);
            }
        }
    }

    /** 解析实际模式：兼容旧 sandbox-enabled 开关。 */
    private String resolveMode() {
        String configured = filesystem.getMode() == null ? "local" : filesystem.getMode();
        if ("local".equals(configured) && agentProperties != null && agentProperties.isSandboxEnabled()) {
            return "docker";
        }
        return configured;
    }

    private String resolveDockerImage() {
        FilesystemProperties.Docker docker = filesystem.getDocker();
        if (agentProperties != null && agentProperties.isSandboxEnabled()
                && agentProperties.getSandboxImage() != null
                && !agentProperties.getSandboxImage().isBlank()
                && (docker.getImage() == null
                        || "ubuntu:24.04".equals(docker.getImage()))) {
            return agentProperties.getSandboxImage();
        }
        return docker.getImage();
    }

    private LocalFilesystemSpec buildLocal(IsolationScope scope, Path workspace) {
        String name = agentProperties == null ? "agent" : agentProperties.getName();
        return new LocalFilesystemSpec()
                .project(Path.of("").toAbsolutePath().normalize())
                .mode(LocalFsMode.ROOTED)
                .inheritEnv(false)
                .env("DEMO_AGENT", name)
                .executeTimeoutSeconds(60)
                .maxOutputBytes(50_000)
                .isolationScope(scope);
    }

    private SandboxFilesystemSpec buildDocker(IsolationScope scope) {
        FilesystemProperties.Docker docker = filesystem.getDocker();
        DockerFilesystemSpec spec = new DockerFilesystemSpec()
                .image(resolveDockerImage())
                .memorySizeBytes(docker.getMemorySizeBytes())
                .cpuCount(docker.getCpuCount())
                .workspaceRoot(filesystem.getWorkspaceRoot())
                .environment(docker.getEnvironment());
        if (!blank(docker.getNetwork())) {
            spec.network(docker.getNetwork());
        }
        if (docker.getExposedPorts() != null && !docker.getExposedPorts().isEmpty()) {
            spec.exposedPorts(docker.getExposedPorts().stream().mapToInt(Integer::intValue).toArray());
        }
        return spec.isolationScope(scope);
    }

    private SandboxFilesystemSpec buildKubernetes(IsolationScope scope) {
        FilesystemProperties.Kubernetes k8s = filesystem.getKubernetes();
        KubernetesFilesystemSpec spec = new KubernetesFilesystemSpec()
                .namespace(k8s.getNamespace())
                .warmPoolName(k8s.getWarmPoolName())
                .workspaceRoot(filesystem.getWorkspaceRoot())
                .fileApiBaseDir(k8s.getFileApiBaseDir())
                .serverPort(k8s.getServerPort());
        if (!blank(k8s.getApiUrl())) {
            spec.apiUrl(k8s.getApiUrl());
        }
        if (!blank(k8s.getGatewayName())) {
            spec.gatewayName(k8s.getGatewayName());
        }
        if (!blank(k8s.getGatewayNamespace())) {
            spec.gatewayNamespace(k8s.getGatewayNamespace());
        }
        if (!blank(k8s.getGatewayScheme())) {
            spec.gatewayScheme(k8s.getGatewayScheme());
        }
        return spec.isolationScope(scope);
    }

    private SandboxFilesystemSpec buildE2b(IsolationScope scope) {
        FilesystemProperties.E2b e2b = filesystem.getE2b();
        E2bFilesystemSpec spec = new E2bFilesystemSpec()
                .apiKey(e2b.getApiKey())
                .templateId(e2b.getTemplateId())
                .workspaceRoot(filesystem.getWorkspaceRoot())
                .sandboxTimeoutSeconds(e2b.getSandboxTimeoutSeconds());
        if (!blank(e2b.getApiBaseUrl())) {
            spec.apiBaseUrl(e2b.getApiBaseUrl());
        }
        if (!blank(e2b.getDomain())) {
            spec.domain(e2b.getDomain());
        }
        if (!blank(e2b.getRunUser())) {
            spec.runUser(e2b.getRunUser());
        }
        return spec.isolationScope(scope);
    }

    private SandboxFilesystemSpec buildDaytona(IsolationScope scope) {
        FilesystemProperties.Daytona daytona = filesystem.getDaytona();
        DaytonaFilesystemSpec spec = new DaytonaFilesystemSpec()
                .apiKey(daytona.getApiKey())
                .controlPlaneBaseUrl(daytona.getControlPlaneBaseUrl())
                .image(daytona.getImage())
                .cpu(daytona.getCpu())
                .memory(daytona.getMemory())
                .disk(daytona.getDisk())
                .workspaceRoot(filesystem.getWorkspaceRoot());
        if (!blank(daytona.getToolboxBaseUrl())) {
            spec.toolboxBaseUrl(daytona.getToolboxBaseUrl());
        }
        if (!blank(daytona.getSnapshotId())) {
            spec.snapshotId(daytona.getSnapshotId());
        }
        return spec.isolationScope(scope);
    }

    private SandboxFilesystemSpec buildAgentRun(IsolationScope scope) {
        FilesystemProperties.AgentRun agentRun = filesystem.getAgentrun();
        AgentRunFilesystemSpec spec = new AgentRunFilesystemSpec()
                .apiKey(agentRun.getApiKey())
                .accountId(agentRun.getAccountId())
                .region(agentRun.getRegion())
                .templateName(agentRun.getTemplateName())
                .workspaceRoot(filesystem.getWorkspaceRoot())
                .sandboxIdleTimeoutSeconds(agentRun.getSandboxIdleTimeoutSeconds());
        if (!blank(agentRun.getDataPlaneBaseUrl())) {
            spec.dataPlaneBaseUrl(agentRun.getDataPlaneBaseUrl());
        }
        if (!blank(agentRun.getMcpServerUrl())) {
            spec.mcpServerUrl(agentRun.getMcpServerUrl());
        }
        if (!blank(agentRun.getMcpEndpoint())) {
            spec.mcpEndpoint(agentRun.getMcpEndpoint());
        }
        return spec.isolationScope(scope);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
