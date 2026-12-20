package org.example.scaffold.controller.admin;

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
 * 管理后台页面入口：把 {@code /admin} 映射到静态资源 {@code static/admin.html}。
 *
 * <p>页面本体是零构建的原生 HTML/CSS/JS；页面本身不含任何敏感数据，
 * 所有数据接口都在 {@code /api/admin/**} 下并受管理后台令牌保护。
 */
@RestController
public class AdminPageController {

    /** 管理后台页面静态资源。 */
    private static final Resource ADMIN_PAGE = new ClassPathResource("static/admin.html");

    /** 管理后台 HTML：{@code /admin} 与 {@code /admin/} 等价。 */
    @GetMapping(value = {"/admin", "/admin/"}, produces = MediaType.TEXT_HTML_VALUE)
    public Mono<ResponseEntity<Resource>> adminPage() {
        if (!ADMIN_PAGE.exists()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "管理后台页面资源缺失");
        }
        return Mono.just(ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noCache())
                .body(ADMIN_PAGE));
    }
}
