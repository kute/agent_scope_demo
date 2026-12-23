package org.example.scaffold.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 外部渠道适配配置，绑定 {@code demo.channel.*}。
 *
 * <p>支持飞书、钉钉、GitHub、GitLab、企业微信五种官方 Channel 适配器；
 * 每个渠道通过 {@code options} 透传平台参数，其中密钥字段不参与日志与 toString。
 * 默认关闭；启用后需在鉴权白名单中放行 {@code /api/channels/**}（渠道自身完成签名校验）。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.channel")
public class ChannelProperties {

    /** 是否启用外部渠道适配。 */
    private boolean enabled = false;

    /** 渠道列表。 */
    @Valid
    private List<Channel> channels = new ArrayList<>();

    /** 单个渠道配置。 */
    @Data
    public static class Channel {

        /** 渠道唯一标识，对应回调路径中的 {@code channelId}。 */
        @NotBlank
        private String id;

        /** 渠道类型：feishu / dingtalk / github / gitlab / wecom。 */
        @NotBlank
        private String type;

        /** 路由到的 Agent 标识，默认与 Gateway 主 Agent 一致。 */
        @NotBlank
        private String agentId = "main";

        /** 平台参数，透传给官方 {@code fromProperties}；可能包含密钥，不参与 toString。 */
        @ToString.Exclude
        private Map<String, Object> options = new LinkedHashMap<>();
    }
}
