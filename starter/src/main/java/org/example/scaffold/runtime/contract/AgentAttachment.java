package org.example.scaffold.runtime.contract;

import java.util.Locale;
import java.util.Objects;

/**
 * 随命令下发的附件载荷：运行时据此组装多模态用户消息。
 *
 * <p>表示方式由上游（Worker）决定，运行时只做映射：
 * <ul>
 *   <li>图片：{@code base64Data} 非空 → 运行时构造 {@code ImageBlock(Base64Source)}；</li>
 *   <li>音频 / 视频：{@code base64Data} 非空 → 运行时构造 {@code DataBlock(Base64Source)}；</li>
 *   <li>文本类或无法解析的附件：{@code textContent} 非空 → 运行时构造文本块
 *       （文本类为截断后的文件内容，其余为「不支持解析」的说明）。</li>
 * </ul>
 *
 * <p>不在此处保存字节数组，避免命令对象长期持有大对象；Base64 字符串同样不进入日志。
 *
 * @param name        原始文件名（展示与提示用）
 * @param mediaType   MIME 类型
 * @param base64Data  图片的 Base64 数据，可为空
 * @param textContent 文本化内容或说明，可为空
 */
public record AgentAttachment(String name, String mediaType, String base64Data, String textContent) {

    /** 紧凑构造器：校验必填字段，且至少提供一种表示。 */
    public AgentAttachment {
        name = name == null || name.isBlank() ? "未命名附件" : name;
        mediaType = mediaType == null || mediaType.isBlank()
                ? "application/octet-stream"
                : mediaType;
        boolean hasBase64 = base64Data != null && !base64Data.isBlank();
        boolean hasText = textContent != null && !textContent.isBlank();
        if (!hasBase64 && !hasText) {
            throw new IllegalArgumentException("附件必须提供 base64Data 或 textContent 之一");
        }
        Objects.requireNonNull(name, "name 不能为空");
    }

    /** 是否为图片。 */
    public boolean isImage() {
        return mediaType.toLowerCase(Locale.ROOT).startsWith("image/");
    }

    /** 是否为音频。 */
    public boolean isAudio() {
        return mediaType.toLowerCase(Locale.ROOT).startsWith("audio/");
    }

    /** 是否为视频。 */
    public boolean isVideo() {
        return mediaType.toLowerCase(Locale.ROOT).startsWith("video/");
    }

    /** 是否为图片、音频或视频等可直接以二进制块送入模型的媒体类型。 */
    public boolean isBinaryMedia() {
        return isImage() || isAudio() || isVideo();
    }

    /** 是否带有可用的图片数据（兼容旧方法）。 */
    public boolean hasImageData() {
        return isImage() && base64Data != null && !base64Data.isBlank();
    }

    /** 是否带有可用的二进制媒体数据。 */
    public boolean hasBinaryMediaData() {
        return isBinaryMedia() && base64Data != null && !base64Data.isBlank();
    }

    /** 日志友好字符串：不输出文件名与内容。 */
    @Override
    public String toString() {
        return "AgentAttachment[mediaType=" + mediaType
                + ", image=" + hasImageData()
                + ", textChars=" + (textContent == null ? 0 : textContent.length()) + "]";
    }
}
