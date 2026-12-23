package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 技能自学习与后台整理配置，绑定 {@code demo.agent.skills.learning.*}。
 *
 * <p>对应 Harness 的技能管理工具、晋升门禁与后台整理能力：默认关闭；
 * 开启后 Agent 可以提议新技能草稿，经门禁检查后晋升，并由后台定时任务归档长期未使用的技能。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.skills.learning")
public class SkillLearningProperties {

    /** 是否启用技能自学习（技能管理工具 + 晋升门禁 + 后台整理总开关）。 */
    private boolean enabled = false;

    /** 是否自动晋升（跳过草稿审核）；仅测试环境建议开启。 */
    private boolean autoPromote = false;

    /** 写入技能前是否执行安全扫描。 */
    private boolean securityScan = true;

    /** 草稿目录（工作区相对路径）。 */
    private String draftsDir = "skills/_drafts";

    /** 正式技能目录（工作区相对路径）。 */
    private String mainDir = "skills";

    /** 当前部署环境标签，用于可见性过滤。 */
    private String environment = "dev";

    /** 晋升门禁：reject-all（默认拒绝）/ local（本地命令行确认）。 */
    @Pattern(regexp = "reject-all|local", message = "demo.agent.skills.learning.promotion-gate 仅支持 reject-all / local")
    private String promotionGate = "reject-all";

    /** 灰度可见比例（0~100），0 表示不启用灰度过滤。 */
    @Min(0)
    private int canaryPercent = 0;

    /** 允许列表，非空时仅列表中技能可见。 */
    private List<String> allowList = new ArrayList<>();

    /** 后台整理（SkillCurator）配置。 */
    private Curator curator = new Curator();

    /** 后台整理配置。 */
    @Data
    public static class Curator {

        /** 是否启用后台整理。 */
        private boolean enabled = false;

        /** 整理周期（小时）。 */
        @Min(1)
        private int intervalHours = 168;

        /** 多久未使用标记为 stale（天）。 */
        @Min(1)
        private int staleAfterDays = 30;

        /** 多久未使用归档（天）。 */
        @Min(1)
        private int archiveAfterDays = 90;

        /** 伞形合并模式：DISABLED / DRY_RUN_ONLY。 */
        @Pattern(regexp = "DISABLED|DRY_RUN_ONLY",
                message = "demo.agent.skills.learning.curator.umbrella-pass-mode 仅支持 DISABLED / DRY_RUN_ONLY")
        private String umbrellaPassMode = "DISABLED";
    }
}
