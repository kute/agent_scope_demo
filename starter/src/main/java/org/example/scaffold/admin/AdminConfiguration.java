package org.example.scaffold.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import javax.sql.DataSource;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.properties.AdminProperties;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 管理后台装配：令牌服务、鉴权过滤器、配置存储与查询服务。
 *
 * <p>管理后台只提供运维能力，不参与业务链路；未配置 {@code demo.admin.password} 时
 * 所有 {@code /api/admin/**} 接口返回 403。
 */
@Configuration
@EnableConfigurationProperties(AdminProperties.class)
public class AdminConfiguration {

    /**
     * 管理后台令牌服务。
     *
     * @param properties 管理后台配置
     * @return AdminTokenService
     */
    @Bean
    public AdminTokenService adminTokenService(AdminProperties properties) {
        return new AdminTokenService(properties);
    }

    /**
     * 管理后台鉴权过滤器。
     *
     * @param tokenService 令牌服务
     * @param objectMapper JSON 序列化器
     * @return AdminAuthWebFilter
     */
    @Bean
    public AdminAuthWebFilter adminAuthWebFilter(
            AdminTokenService tokenService, ObjectMapper objectMapper) {
        return new AdminAuthWebFilter(tokenService, objectMapper);
    }

    /**
     * 管理后台配置存储。
     *
     * @param dataSource 数据源
     * @return AdminConfigStore
     */
    @Bean
    public AdminConfigStore adminConfigStore(DataSource dataSource) {
        return new JdbcAdminConfigStore(new JdbcTemplate(dataSource));
    }

    /**
     * 管理后台配置服务。
     *
     * @param store        配置存储
     * @param objectMapper JSON 序列化器
     * @return AdminConfigService
     */
    @Bean
    public AdminConfigService adminConfigService(
            AdminConfigStore store, ObjectMapper objectMapper) {
        return new AdminConfigService(store, objectMapper);
    }

    /**
     * 工具与技能注册表服务。
     *
     * @param toolExtensions 工具扩展
     * @param configService  管理配置服务
     * @return AdminRegistryService
     */
    @Bean
    public AdminRegistryService adminRegistryService(
            List<ToolExtension> toolExtensions, AdminConfigService configService) {
        return new AdminRegistryService(toolExtensions, configService);
    }

    /**
     * 管理后台查询服务。
     *
     * @param dataSource 数据源
     * @param cipher     消息正文加解密组件
     * @return AdminQueryService
     */
    @Bean
    public AdminQueryService adminQueryService(DataSource dataSource, SensitiveTextCipher cipher) {
        return new AdminQueryService(new JdbcTemplate(dataSource), cipher);
    }

    /**
     * 自定义工具与技能存储。
     *
     * @param dataSource   数据源
     * @param objectMapper JSON 序列化器
     * @return CustomRegistryStore
     */
    @Bean
    public CustomRegistryStore customRegistryStore(DataSource dataSource, ObjectMapper objectMapper) {
        return new JdbcCustomRegistryStore(new JdbcTemplate(dataSource), objectMapper);
    }

    /**
     * 自定义工具与技能服务（校验 + 落库 + 运行期读取）。
     *
     * @param store           自定义资源存储
     * @param registryService 内置工具/技能注册表
     * @return CustomRegistryService
     */
    @Bean
    public CustomRegistryService customRegistryService(
            CustomRegistryStore store, AdminRegistryService registryService) {
        return new CustomRegistryService(store, registryService);
    }
}
