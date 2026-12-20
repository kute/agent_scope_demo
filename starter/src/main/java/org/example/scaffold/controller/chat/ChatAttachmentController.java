package org.example.scaffold.controller.chat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.attachment.AttachmentRef;
import org.example.scaffold.attachment.AttachmentService;
import org.example.scaffold.auth.AuthWebFilter;
import org.example.scaffold.auth.RequestIdentity;
import org.example.scaffold.properties.AttachmentProperties;
import org.example.scaffold.properties.RunProperties;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 聊天附件 API（WebFlux）：上传、预览/下载与删除。
 *
 * <p>接口列表：
 * <ul>
 *   <li>{@code POST /api/chat/attachments}（multipart/form-data，字段名 {@code file}）：上传附件，返回附件引用；</li>
 *   <li>{@code GET /api/chat/attachments/{attachmentId}}：读取附件字节，用于页面缩略图与历史消息展示；</li>
 *   <li>{@code DELETE /api/chat/attachments/{attachmentId}}：删除尚未发送的附件。</li>
 * </ul>
 *
 * <p>约定：
 * <ul>
 *   <li>归属校验统一由 {@link AttachmentService} 完成：非本人的附件按不存在处理（400），避免资源枚举；</li>
 *   <li>大小上限以 {@code demo.attachment.max-file-size} 为准，先用声明长度快速拒绝，再对实际字节二次校验；</li>
 *   <li>字节落地与读取全部走存储策略（当前为本地固定目录），控制器不感知存储细节；</li>
 *   <li>所有 JDBC/文件 IO 阻塞调用调度到 {@link Schedulers#boundedElastic()}，不占用 Netty 事件循环；</li>
 *   <li>日志只输出附件标识、类型与大小，不输出文件名与内容。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/chat/attachments")
@Slf4j
public class ChatAttachmentController {

    private final AttachmentService attachmentService;
    private final AttachmentProperties attachmentProperties;
    private final RunProperties runProperties;

    /**
     * 创建附件控制器。
     *
     * @param attachmentService    附件业务服务
     * @param attachmentProperties 附件配置
     * @param runProperties        run 配置（读取未启用鉴权时的默认用户）
     */
    public ChatAttachmentController(
            AttachmentService attachmentService,
            AttachmentProperties attachmentProperties,
            RunProperties runProperties) {
        if (attachmentService == null || attachmentProperties == null || runProperties == null) {
            throw new IllegalArgumentException("ChatAttachmentController 依赖不能为空");
        }
        this.attachmentService = attachmentService;
        this.attachmentProperties = attachmentProperties;
        this.runProperties = runProperties;
    }

    /** 上传附件：成功返回 201 与附件引用。 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<ResponseEntity<AttachmentRef>> upload(
            @RequestPart("file") FilePart file,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        long maxBytes = attachmentProperties.maxFileSizeBytes();
        long declared = file.headers().getContentLength();
        if (declared > maxBytes) {
            return Mono.error(new IllegalArgumentException(
                    "附件大小超过上限 " + (maxBytes / 1024 / 1024) + " MB"));
        }
        MediaType contentType = file.headers().getContentType();
        String mediaType = contentType == null ? null : contentType.toString();
        String filename = file.filename();
        return DataBufferUtils.join(file.content())
                .map(ChatAttachmentController::toBytes)
                .flatMap(bytes -> blocking(() -> {
                    if (bytes.length > maxBytes) {
                        throw new IllegalArgumentException(
                                "附件大小超过上限 " + (maxBytes / 1024 / 1024) + " MB");
                    }
                    return attachmentService.upload(userId, sessionId, filename, mediaType, bytes);
                }))
                .map(ref -> {
                    log.info("[attachment] HTTP 上传完成：id={}，userId={}，mediaType={}，size={}",
                            ref.id(), userId, ref.mediaType(), ref.size());
                    return ResponseEntity.status(HttpStatus.CREATED).body(ref);
                });
    }

    /** 读取附件字节：图片以 inline 方式返回，供页面缩略图与历史消息直接渲染。 */
    @GetMapping("/{attachmentId}")
    public Mono<ResponseEntity<byte[]>> download(
            @PathVariable String attachmentId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        return blocking(() -> attachmentService.load(userId, attachmentId))
                .map(resolved -> ResponseEntity.ok()
                        .contentType(parseMediaType(resolved.ref().mediaType()))
                        .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate())
                        .header(
                                HttpHeaders.CONTENT_DISPOSITION,
                                "inline; filename*=UTF-8''"
                                        + URLEncoder.encode(resolved.ref().name(), StandardCharsets.UTF_8))
                        .body(resolved.data()));
    }

    /** 删除附件（用于清理尚未发送的附件）。 */
    @DeleteMapping("/{attachmentId}")
    public Mono<ResponseEntity<Void>> delete(
            @PathVariable String attachmentId, ServerWebExchange exchange) {
        String userId = currentUserId(exchange);
        return blocking(() -> {
                    attachmentService.delete(userId, attachmentId);
                    return ResponseEntity.noContent().<Void>build();
                });
    }

    /** 把聚合后的数据缓冲转换为字节数组并释放缓冲。 */
    private static byte[] toBytes(DataBuffer buffer) {
        byte[] bytes = new byte[buffer.readableByteCount()];
        buffer.read(bytes);
        DataBufferUtils.release(buffer);
        return bytes;
    }

    /** 解析 MIME 类型，非法类型降级为二进制流。 */
    private static MediaType parseMediaType(String mediaType) {
        try {
            return MediaType.parseMediaType(mediaType);
        } catch (RuntimeException e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    /** 解析当前用户：鉴权开启取请求身份，否则取默认用户。 */
    private String currentUserId(ServerWebExchange exchange) {
        return AuthWebFilter.identity(exchange)
                .map(RequestIdentity::userId)
                .orElseGet(runProperties::getDefaultUserId);
    }

    /** 阻塞调用统一调度到 boundedElastic。 */
    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
    }
}
