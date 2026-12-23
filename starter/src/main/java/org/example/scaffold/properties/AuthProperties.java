package org.example.scaffold.properties;

import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 最小鉴权配置，绑定 {@code demo.auth.*}。
 *
 * <p>默认关闭（{@code enabled=false}），关闭时不注册鉴权过滤器，保持本地开发体验不变；
 * 生产环境必须开启并只通过环境变量或本地忽略配置注入 {@code api-key}。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.auth")
public class AuthProperties {

    /** 是否启用鉴权；默认关闭。 */
    private boolean enabled = false;

    /** 鉴权模式：当前仅支持 {@code apikey}，为后续 {@code jwt} / OAuth2 Resource Server 预留。 */
    @NotBlank
    private String mode = "apikey";

    /**
     * API Key 密钥，敏感配置；只允许从环境变量或本地忽略文件注入，禁止提交到仓库。
     * 日志输出时自动脱敏。
     */
    @ToString.Exclude
    private String apiKey = "";

    /** 通过 API Key 认证后映射的用户标识，用于后续 run 归属校验。 */
    @NotBlank
    private String apiKeyUserId = "api-key-user";

    /** 通过 API Key 认证后授予的角色集合。 */
    private List<String> apiKeyRoles = new ArrayList<>(List.of("USER"));

    /** 免鉴权公开路径白名单，支持 Ant 风格模式。 */
    private List<String> publicPaths =
            new ArrayList<>(List.of("/health", "/actuator/health", "/api/channels/**"));

    /** 当前配置的 API Key 是否非空，仅用于启动校验与日志，不泄露具体值。 */
    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}
