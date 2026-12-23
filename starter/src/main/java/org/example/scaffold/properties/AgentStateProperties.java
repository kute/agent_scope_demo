package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * AgentState 落库配置，绑定 {@code agentscope.state.*}（脚手架层配置，与演示业务无关）。
 *
 * <p>Harness 的上下文压缩负责运行期的摘要压缩；这里的配置是该机制之外的持久化兜底，
 * 限制单次保存到 {@code agentscope_sessions} 的上下文消息数，避免压缩关闭或压缩失败时状态 JSON 无限膨胀。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "agentscope.state")
public class AgentStateProperties {

    /**
     * 保存 {@code agent_state} 时最多保留的上下文消息条数（含 compaction 摘要消息）。
     * 默认 40：略高于 Harness 的压缩触发阈值（30 条），正常情况下不会先于压缩生效。
     * 0 表示关闭裁剪（不限制条数）；负数非法。
     */
    @Min(0)
    private int contextKeepMessages = 40;

    /**
     * AgentState 持久化后端：{@code jdbc}（默认，官方 JdbcAgentStateStore）或
     * {@code redis}（官方 RedisAgentStateStore，需启用 {@code agentscope.redis.enabled=true}）。
     * 两种实现都会继续套用落库裁剪与权限感知装饰器。
     */
    @jakarta.validation.constraints.Pattern(regexp = "jdbc|redis", message = "agentscope.state.store 仅支持 jdbc / redis")
    private String store = "jdbc";

}
