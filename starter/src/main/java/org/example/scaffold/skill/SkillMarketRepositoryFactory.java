package org.example.scaffold.skill;

import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.GitSkillRepository;
import io.agentscope.core.skill.repository.mysql.MysqlSkillRepository;
import io.agentscope.core.skill.repository.postgresql.PostgresSkillRepository;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.SkillMarketProperties;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 技能市场仓库工厂：按配置创建官方 Git / MySQL / PostgreSQL 技能仓库。
 *
 * <p>数据库类仓库固定以 {@code createIfNotExist=false} 构建，应用不自动建表，
 * 建表脚本由 {@code db/schema-skill-mysql.sql} 与 {@code db/schema-skill-postgresql.sql} 维护。
 */
@Slf4j
public final class SkillMarketRepositoryFactory {

    private SkillMarketRepositoryFactory() {
    }

    /**
     * 构建所有已启用的市场仓库。
     *
     * @param properties 技能市场配置
     * @return 注册表
     */
    public static SkillRepositoryRegistry build(SkillMarketProperties properties) {
        List<AgentSkillRepository> repositories = new ArrayList<>();
        if (properties.getRepositories() != null) {
            for (SkillMarketProperties.Repository repo : properties.getRepositories()) {
                if (repo == null || !repo.isEnabled()) {
                    continue;
                }
                String type = repo.getType() == null
                        ? "git"
                        : repo.getType().trim().toLowerCase(java.util.Locale.ROOT);
                AgentSkillRepository repository = switch (type) {
                    case "git" -> buildGit(repo);
                    case "mysql" -> buildMysql(repo);
                    case "postgresql", "postgres" -> buildPostgresql(repo);
                    default -> throw new IllegalArgumentException(
                            "不支持的技能仓库类型：" + repo.getType()
                                    + "（仅支持 git / mysql / postgresql）");
                };
                repositories.add(repository);
                log.info("[skill] 已装载技能市场仓库：type={}，source={}",
                        type, repository.getSource());
            }
        }
        return new SkillRepositoryRegistry(repositories);
    }

    private static AgentSkillRepository buildGit(SkillMarketProperties.Repository repo) {
        SkillMarketProperties.Git git = repo.getGit();
        if (git == null || git.getRemoteUrl() == null || git.getRemoteUrl().isBlank()) {
            throw new IllegalArgumentException("git 技能仓库必须配置 remote-url");
        }
        Path localPath = git.getLocalPath() == null || git.getLocalPath().isBlank()
                ? null
                : Path.of(git.getLocalPath());
        String branch = git.getBranch() == null || git.getBranch().isBlank() ? null : git.getBranch();
        String source = git.getSourceLabel() == null || git.getSourceLabel().isBlank()
                ? "git-skill-repo"
                : git.getSourceLabel();
        GitSkillRepository repository = new GitSkillRepository(
                git.getRemoteUrl(), branch, localPath, source, git.isAutoSync(), null);
        repository.setWriteable(git.isWritable());
        return repository;
    }

    private static AgentSkillRepository buildMysql(SkillMarketProperties.Repository repo) {
        SkillMarketProperties.Mysql mysql = repo.getMysql();
        if (mysql == null || mysql.getUrl() == null || mysql.getUrl().isBlank()) {
            throw new IllegalArgumentException("mysql 技能仓库必须配置 url");
        }
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(mysql.getUrl(), mysql.getUsername(), mysql.getPassword());
        MysqlSkillRepository.Builder builder = MysqlSkillRepository.builder(dataSource)
                .skillsTableName(defaultIfBlank(mysql.getSkillsTableName(), "agentscope_skills"))
                .resourcesTableName(defaultIfBlank(
                        mysql.getResourcesTableName(), "agentscope_skill_resources"))
                .createIfNotExist(false)
                .writeable(mysql.isWritable());
        if (mysql.getDatabase() != null && !mysql.getDatabase().isBlank()) {
            builder.databaseName(mysql.getDatabase());
        }
        return builder.build();
    }

    private static AgentSkillRepository buildPostgresql(SkillMarketProperties.Repository repo) {
        SkillMarketProperties.Postgresql pg = repo.getPostgresql();
        if (pg == null || pg.getUrl() == null || pg.getUrl().isBlank()) {
            throw new IllegalArgumentException("postgresql 技能仓库必须配置 url");
        }
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(pg.getUrl(), pg.getUsername(), pg.getPassword());
        return PostgresSkillRepository.builder(dataSource)
                .schemaName(defaultIfBlank(pg.getSchemaName(), "agentscope"))
                .skillsTableName(defaultIfBlank(pg.getSkillsTableName(), "agentscope_skills"))
                .resourcesTableName(defaultIfBlank(
                        pg.getResourcesTableName(), "agentscope_skill_resources"))
                .createIfNotExist(false)
                .writeable(pg.isWritable())
                .build();
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
