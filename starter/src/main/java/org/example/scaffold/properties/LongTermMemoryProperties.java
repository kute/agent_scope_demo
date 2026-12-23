package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 外部长期记忆配置，绑定 {@code demo.agent.long-term-memory.*}。
 *
 * <p>当前示例接入 Mem0：推理前按当前用户检索长期记忆并注入临时上下文，调用结束后异步记录本轮对话。
 * API Key 只从环境变量或本地忽略文件注入，不参与 toString。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.long-term-memory")
public class LongTermMemoryProperties {

    /** 是否启用外部长期记忆。 */
    private boolean enabled = false;

    /** 记忆后端：当前支持 {@code mem0}。 */
    @Pattern(regexp = "mem0", message = "demo.agent.long-term-memory.provider 当前仅支持 mem0")
    private String provider = "mem0";

    /** 使用方式：{@code record} / {@code retrieve} / {@code both}。 */
    @Pattern(regexp = "record|retrieve|both", message = "demo.agent.long-term-memory.mode 仅支持 record / retrieve / both")
    private String mode = "both";

    /** Mem0 服务地址，自建示例 {@code http://localhost:8000}。 */
    private String apiBaseUrl = "http://localhost:8000";

    /** Mem0 API Key；敏感字段，不参与 toString。 */
    @ToString.Exclude
    private String apiKey = "";

    /** Mem0 API 类型：{@code platform}（SaaS）或 {@code self-hosted}（自建）。 */
    @Pattern(regexp = "platform|self-hosted", message = "demo.agent.long-term-memory.api-type 仅支持 platform / self-hosted")
    private String apiType = "platform";

    /** Agent 级记忆标识。 */
    private String agentName = "score-demo-agent";

    /** Mem0 请求超时。 */
    private Duration timeout = Duration.ofSeconds(15);

    /** 写入与检索时附加的元数据过滤条件。 */
    private Map<String, Object> metadata = new LinkedHashMap<>();

    /** 按 userId 缓存 Mem0 实例的最大数量（避免单实例服务内存无限增长）。 */
    @Min(1)
    private int maxUserInstances = 256;

    /** 是否异步记录对话（不阻塞当前模型回复）。 */
    private boolean asyncRecord = true;
}
