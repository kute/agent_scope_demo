package org.example.scaffold.controller.chat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * 聊天页面入口：把 {@code /chat} 映射到静态资源 {@code static/chat.html}，并把根路径重定向到聊天页。
 *
 * <p>页面本体是零构建的原生 HTML/CSS/JS（{@code static/chat.html}、{@code chat.css}、{@code chat.js}），
 * 随应用一起打包，服务启动后直接访问 {@code http://localhost:8081/chat} 即可使用。
 *
 * <p>注意：页面与脚本必须加入 {@code demo.auth.public-paths} 白名单，否则浏览器在未携带
 * {@code X-API-Key} 时无法加载页面；接口调用仍由页面按需附加 API Key。
 */
@RestController
public class ChatPageController {

    /** 聊天页面静态资源。 */
    private static final Resource CHAT_PAGE = new ClassPathResource("static/chat.html");

    /** 聊天页面 HTML：{@code /chat} 与 {@code /chat/} 等价。 */
    @GetMapping(value = {"/chat", "/chat/"}, produces = MediaType.TEXT_HTML_VALUE)
    public Mono<ResponseEntity<Resource>> chatPage() {
        if (!CHAT_PAGE.exists()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "聊天页面资源缺失");
        }
        return Mono.just(ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noCache())
                .body(CHAT_PAGE));
    }

    /** 根路径重定向到聊天页面。 */
    @GetMapping("/")
    public Mono<ResponseEntity<Void>> root() {
        return Mono.just(ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/chat"))
                .build());
    }
}
