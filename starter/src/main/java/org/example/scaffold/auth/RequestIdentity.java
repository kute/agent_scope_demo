package org.example.scaffold.auth;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * 当前请求的已认证身份：写入 WebFlux {@code ServerWebExchange} 属性，供控制器或业务层读取。
 *
 * @param userId 用户标识，不能为空
 * @param roles  角色集合（不可变）；为空时表示无角色
 */
public record RequestIdentity(String userId, Set<String> roles) {

    /** 规范化构造：校验 userId 非空并复制不可变角色集合。 */
    public RequestIdentity {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("身份 userId 不能为空");
        }
        userId = userId.trim();
        roles = roles == null
                ? Set.of()
                : roles.stream()
                        .filter(role -> role != null && !role.isBlank())
                        .map(String::trim)
                        .collect(Collectors.toUnmodifiableSet());
    }

    /** 判断当前身份是否拥有指定角色（忽略大小写）。 */
    public boolean hasRole(String role) {
        if (role == null || role.isBlank()) {
            return false;
        }
        return roles.stream().anyMatch(candidate -> candidate.equalsIgnoreCase(role.trim()));
    }
}
