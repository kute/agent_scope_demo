package org.example.scaffold.attachment;

import java.util.Objects;

/**
 * 附件引用：对外暴露的最小元数据（不含字节、不含存储细节）。
 *
 * @param id        附件标识
 * @param name      原始文件名（展示用）
 * @param mediaType MIME 类型
 * @param size      字节数
 * @param url       预览/下载地址（相对当前站点）
 */
public record AttachmentRef(String id, String name, String mediaType, long size, String url) {

    /** 紧凑构造器：校验必填字段。 */
    public AttachmentRef {
        Objects.requireNonNull(id, "id 不能为空");
        name = name == null || name.isBlank() ? "未命名附件" : name.trim();
        mediaType = mediaType == null || mediaType.isBlank() ? "application/octet-stream" : mediaType.trim();
        url = url == null || url.isBlank() ? defaultUrl(id) : url;
    }

    /** 是否为图片（用于决定缩略图与多模态注入方式）。 */
    public boolean isImage() {
        return mediaType.toLowerCase(java.util.Locale.ROOT).startsWith("image/");
    }

    /** 是否为音频。 */
    public boolean isAudio() {
        return mediaType.toLowerCase(java.util.Locale.ROOT).startsWith("audio/");
    }

    /** 是否为视频。 */
    public boolean isVideo() {
        return mediaType.toLowerCase(java.util.Locale.ROOT).startsWith("video/");
    }

    /**
     * 是否为二进制媒体（图片 / 音频 / 视频）：这类附件需要以 Base64 多模态块注入模型输入，
     * 而不是按纯文本内容注入。
     */
    public boolean isBinaryMedia() {
        return isImage() || isAudio() || isVideo();
    }

    /** 默认下载地址。 */
    public static String defaultUrl(String id) {
        return "/api/chat/attachments/" + id;
    }
}
