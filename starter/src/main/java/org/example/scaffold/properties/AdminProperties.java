package org.example.scaffold.properties;

import java.time.Duration;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 管理后台配置，绑定 {@code demo.admin.*}。
 *
 * <p>管理后台需要密码进入：{@link #password} 为空时后台整体不可用（登录接口直接返回 403），
 * 密码只允许通过环境变量 {@code DEMO_ADMIN_PASSWORD} 或本地忽略配置注入，禁止提交到仓库。
 */
@Data
@ConfigurationProperties(prefix = "demo.admin")
public class AdminProperties {

    /** 管理后台登录密码；为空表示未启用管理后台。 */
    @ToString.Exclude
    private String password = "";

    /** 登录令牌有效期。 */
    private Duration tokenTtl = Duration.ofHours(8);

    /** 审计日志文件路径（由 log4j2 文件 appender 写入）。 */
    private String auditLogFile = "logs/agent.log";

    /** 审计日志单次最多返回的行数。 */
    private int auditMaxLines = 500;

    /** 是否已配置管理后台密码。 */
    public boolean hasPassword() {
        return password != null && !password.isBlank();
    }
}
