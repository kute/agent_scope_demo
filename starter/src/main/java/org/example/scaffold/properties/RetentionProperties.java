package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 数据保留清理配置，绑定 {@code demo.retention.*}。
 *
 * <p>默认关闭；开启后按 cron 分批清理过期会话消息与终态 run 记录，
 * 清理过程只记录删除数量，不记录消息正文或标题。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.retention")
public class RetentionProperties {

    /** 清理任务开关，默认关闭。 */
    private boolean enabled = false;

    /** 清理任务 cron 表达式（Spring 6 段）。 */
    @NotBlank
    private String cron = "0 30 3 * * *";

    /** 会话消息保留天数。 */
    @Min(1)
    private int messageDays = 90;

    /** 终态 run 记录保留天数。 */
    @Min(1)
    private int runDays = 30;

    /** 单批删除条数上限。 */
    @Min(1)
    private int batchSize = 500;
}
