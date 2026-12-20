package org.example.scaffold.controller.admin;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.AdminTokenService;
import org.example.scaffold.controller.admin.dto.AdminLoginRequest;
import org.example.scaffold.controller.admin.dto.AdminLoginResponse;
import org.example.scaffold.controller.admin.dto.AdminSessionResponse;
import org.example.scaffold.properties.AdminProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 管理后台登录接口。
 *
 * <ul>
 *   <li>{@code POST /api/admin/login}：校验密码并签发令牌；未配置密码返回 403，密码错误返回 401；</li>
 *   <li>{@code GET /api/admin/session}：查询后台是否启用与当前令牌是否有效（免令牌，用于页面初始化）；</li>
 *   <li>{@code POST /api/admin/logout}：注销当前令牌。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin")
@Slf4j
public class AdminAuthController {

    private final AdminTokenService tokenService;
    private final AdminProperties properties;

    /**
     * 创建登录控制器。
     *
     * @param tokenService 令牌服务
     * @param properties   管理后台配置
     */
    public AdminAuthController(AdminTokenService tokenService, AdminProperties properties) {
        this.tokenService = tokenService;
        this.properties = properties;
    }

    /** 登录：成功返回令牌，失败返回 401 / 403。 */
    @PostMapping("/login")
    public Mono<ResponseEntity<AdminLoginResponse>> login(@RequestBody AdminLoginRequest request) {
        if (!tokenService.isConfigured()) {
            return Mono.just(ResponseEntity.status(HttpStatus.FORBIDDEN).build());
        }
        if (!tokenService.matchesPassword(request == null ? null : request.password())) {
            log.warn("[admin] 管理后台登录失败：密码错误");
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        String token = tokenService.issue();
        long expiresInSeconds = properties.getTokenTtl() == null
                ? 0L
                : properties.getTokenTtl().toSeconds();
        log.info("[admin] 管理后台登录成功");
        return Mono.just(ResponseEntity.ok(new AdminLoginResponse(token, expiresInSeconds)));
    }

    /** 查询登录态（免令牌）。 */
    @GetMapping("/session")
    public Mono<AdminSessionResponse> session(
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        return Mono.just(new AdminSessionResponse(
                tokenService.isConfigured(), tokenService.validate(token)));
    }

    /** 注销当前令牌。 */
    @PostMapping("/logout")
    public Mono<ResponseEntity<Void>> logout(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            ServerWebExchange exchange) {
        tokenService.revoke(token);
        return Mono.just(ResponseEntity.noContent().build());
    }
}
