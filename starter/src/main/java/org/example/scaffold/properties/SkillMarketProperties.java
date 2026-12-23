package org.example.scaffold.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 技能市场仓库配置，绑定 {@code demo.agent.skills.market.*}。
 *
 * <p>支持 Git / MySQL / PostgreSQL 三种官方技能仓库实现；仓库可叠加配置，最终再叠加
 * 管理后台的数据库自定义技能覆盖与启停过滤。默认关闭，数据库类仓库不会自动建表，
 * DDL 由 {@code db/schema-skill-*.sql} 维护。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.skills.market")
public class SkillMarketProperties {

    /** 是否启用技能市场仓库。 */
    private boolean enabled = false;

    /** 仓库列表。 */
    @Valid
    private List<Repository> repositories = new ArrayList<>();

    /** 单个市场仓库定义。 */
    @Data
    public static class Repository {

        /** 仓库类型：git / mysql / postgresql。 */
        @NotBlank
        private String type = "git";

        /** 是否启用该仓库。 */
        private boolean enabled = true;

        /** Git 仓库配置。 */
        private Git git = new Git();

        /** MySQL 仓库配置。 */
        private Mysql mysql = new Mysql();

        /** PostgreSQL 仓库配置。 */
        private Postgresql postgresql = new Postgresql();
    }

    /** Git 技能仓库配置。 */
    @Data
    public static class Git {
        /** 远端仓库地址（HTTPS/SSH）。 */
        private String remoteUrl = "";
        /** 分支，可为空使用仓库默认分支。 */
        private String branch = "";
        /** 本地克隆目录，可为空使用临时目录。 */
        private String localPath = "";
        /** 来源标签。 */
        private String sourceLabel = "git-skill-repo";
        /** 是否自动同步远端引用。 */
        private boolean autoSync = true;
        /** 是否允许写回仓库。 */
        private boolean writable = false;
    }

    /** MySQL 技能仓库配置。 */
    @Data
    public static class Mysql {
        /** JDBC 地址。 */
        private String url = "";
        /** 用户名。 */
        private String username = "";
        /** 密码；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String password = "";
        /** 数据库名，可为空使用连接默认库。 */
        private String database = "";
        /** 技能表名。 */
        private String skillsTableName = "agentscope_skills";
        /** 技能资源表名。 */
        private String resourcesTableName = "agentscope_skill_resources";
        /** 是否允许写回数据库。 */
        private boolean writable = false;
    }

    /** PostgreSQL 技能仓库配置。 */
    @Data
    public static class Postgresql {
        /** JDBC 地址。 */
        private String url = "";
        /** 用户名。 */
        private String username = "";
        /** 密码；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String password = "";
        /** Schema 名。 */
        private String schemaName = "agentscope";
        /** 技能表名。 */
        private String skillsTableName = "agentscope_skills";
        /** 技能资源表名。 */
        private String resourcesTableName = "agentscope_skill_resources";
        /** 是否允许写回数据库。 */
        private boolean writable = false;
    }
}
