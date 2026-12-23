package org.example.scaffold.properties;

import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 工具组配置，绑定 {@code demo.agent.tool-groups.*}。
 *
 * <p>工具组用于按需向模型暴露工具：非 basic 组的工具默认不进入模型工具清单，
 * 由模型通过内置 {@code reset_equipped_tools}（meta 工具）按组激活。可配置多组并按需启停。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.tool-groups")
public class ToolGroupProperties {

    /** 是否启用工具组配置。 */
    private boolean enabled = true;

    /** 工具组列表。 */
    @Valid
    private List<Group> groups = new ArrayList<>();

    /** 单个工具组定义。 */
    @Data
    public static class Group {

        /** 组名（不能为保留名 basic）。 */
        private String name;

        /** 组描述，供模型判断何时激活。 */
        private String description;

        /** 初始是否激活。 */
        private boolean active = false;

        /** 组范围：META（默认，可通过 reset_equipped_tools 切换）/ SKILL（绑定技能）。 */
        private String scope = "META";

        /** 绑定技能名（scope=SKILL 时使用）。 */
        private String skillName;

        /** 组内工具名列表。 */
        private List<String> tools = new ArrayList<>();
    }
}
