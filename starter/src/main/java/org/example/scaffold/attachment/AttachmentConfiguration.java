package org.example.scaffold.attachment;

import java.util.List;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.AttachmentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 附件能力装配：存储策略、元数据存储与业务服务。
 *
 * <p>存储策略按 {@code demo.attachment.storage} 从容器中挑选：
 * 当前内置 {@code local}（{@link LocalFileAttachmentStorage}）与 {@code oss}（{@link OssAttachmentStorage}）；
 * 后续新增策略只需注册新的 {@link AttachmentStorage} Bean 并修改配置值，调用方无需改动。
 * 未匹配到策略时启动即失败，避免运行期才发现配置错误。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(AttachmentProperties.class)
public class AttachmentConfiguration {

    /** 附件元数据存储（表 {@code agentscope_attachment}）。 */
    @Bean
    public AttachmentStore attachmentStore(DataSource dataSource) {
        return new JdbcAttachmentStore(new JdbcTemplate(dataSource));
    }

    /** 默认本地存储策略；容器中已存在其它策略 Bean 时不注册。 */
    @Bean
    @ConditionalOnMissingBean(AttachmentStorage.class)
    @ConditionalOnProperty(prefix = "demo.attachment", name = "storage", havingValue = "local", matchIfMissing = true)
    public AttachmentStorage localFileAttachmentStorage(AttachmentProperties properties) {
        return new LocalFileAttachmentStorage(properties.getLocalDir());
    }

    /** OSS 存储策略：仅当 {@code demo.attachment.storage=oss} 时注册并校验必要配置。 */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(AttachmentStorage.class)
    @ConditionalOnProperty(prefix = "demo.attachment", name = "storage", havingValue = "oss")
    public AttachmentStorage ossAttachmentStorage(AttachmentProperties properties) {
        return new OssAttachmentStorage(properties);
    }

    /** 附件业务服务：按配置选中存储策略。 */
    @Bean
    public AttachmentService attachmentService(
            AttachmentProperties properties, List<AttachmentStorage> storages, AttachmentStore store) {
        String wanted = properties.getStorage() == null || properties.getStorage().isBlank()
                ? LocalFileAttachmentStorage.STRATEGY
                : properties.getStorage().trim();
        AttachmentStorage selected = storages.stream()
                .filter(candidate -> candidate.strategy().equalsIgnoreCase(wanted))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "未找到附件存储策略 '" + wanted + "'，可用策略："
                                + storages.stream().map(AttachmentStorage::strategy).collect(Collectors.joining(", "))));
        log.info("[attachment] 附件能力装配完成：enabled={}，strategy={}，maxFileSize={}，maxFilesPerMessage={}",
                properties.isEnabled(), selected.strategy(), properties.maxFileSizeBytes(),
                properties.getMaxFilesPerMessage());
        return new AttachmentService(properties, selected, store);
    }
}
