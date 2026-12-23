package org.example.scaffold.properties;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * 附件配置，绑定 {@code demo.attachment.*}。
 *
 * <p>存储策略通过 {@link #storage} 选择（内置 {@code local} / {@code oss}）；后续新增策略时，
 * 只需注册新的 {@code AttachmentStorage} Bean 并把该值指向新策略名，无需改动调用方。
 */
@Data
@ConfigurationProperties(prefix = "demo.attachment")
public class AttachmentProperties {

    /** 是否启用附件上传。 */
    private boolean enabled = true;

    /** 存储策略名：{@code local} 表示本地文件系统固定目录。 */
    private String storage = "local";

    /** 本地存储根目录（相对路径按进程工作目录解析）。 */
    private String localDir = ".agentscope/uploads";

    /** 单个文件大小上限。 */
    private DataSize maxFileSize = DataSize.ofMegabytes(10);

    /** 单条消息最多携带的附件数量。 */
    private int maxFilesPerMessage = 6;

    /** 文本类附件内联进模型输入时的最大字符数，超出部分截断。 */
    private int inlineTextMaxChars = 20000;

    /** 阿里云 OSS 存储策略配置（{@code demo.attachment.storage=oss} 时生效）。 */
    private Oss oss = new Oss();

    /** 阿里云 OSS 配置；凭据只从环境变量或本地忽略文件注入。 */
    @Data
    public static class Oss {

        /** OSS Endpoint，例如 {@code https://oss-cn-hangzhou.aliyuncs.com}。 */
        private String endpoint = "";

        /** Bucket 名称。 */
        private String bucket = "";

        /** 对象前缀（目录），默认 {@code attachments}。 */
        private String prefix = "attachments";

        /** AccessKey ID；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String accessKeyId = "";

        /** AccessKey Secret；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String accessKeySecret = "";

        /** 临时安全令牌（STS 场景可选）；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String securityToken = "";
    }

    /** 单个文件大小上限（字节）。 */
    public long maxFileSizeBytes() {
        return maxFileSize == null ? DataSize.ofMegabytes(10).toBytes() : maxFileSize.toBytes();
    }
}
