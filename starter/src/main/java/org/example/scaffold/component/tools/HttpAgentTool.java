package org.example.scaffold.component.tools;

import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.message.ToolResultBlock;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.CustomToolDefinition;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

/**
 * 数据库定义的 HTTP 型工具：把模型给出的入参按模板拼装成一次 HTTP 请求，并把响应文本回填给模型。
 *
 * <p>设计要点：
 * <ul>
 *   <li>只做「模板渲染 + 一次 HTTP 调用」，不执行任何动态代码，管理页配置不会变成代码执行入口；</li>
 *   <li>URL 模板中的 {@code {参数名}} 由入参填充并做 URI 编码；未出现在模板中的入参，GET / DELETE
 *       追加为查询参数，POST / PUT / PATCH 作为 JSON 请求体；</li>
 *   <li>非 2xx 响应、超时与网络异常都以 {@code error} 结果返回给模型，让模型能自行纠正或向用户说明，
 *       不直接中断整个 run；</li>
 *   <li>响应文本超过 {@link #MAX_RESPONSE_CHARS} 时截断，避免撑爆上下文。</li>
 * </ul>
 */
@Slf4j
public class HttpAgentTool implements AgentTool {

    /** 回填给模型的响应文本上限。 */
    public static final int MAX_RESPONSE_CHARS = 10_000;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)}");

    private final CustomToolDefinition definition;
    private final WebClient webClient;
    private final Map<String, Object> parameters;

    /**
     * 创建 HTTP 工具。
     *
     * @param definition 工具定义
     * @param webClient  共享的 WebClient
     */
    public HttpAgentTool(CustomToolDefinition definition, WebClient webClient) {
        this.definition = definition;
        this.webClient = webClient;
        this.parameters = definition.parameters() == null ? Map.of() : definition.parameters();
    }

    @Override
    public String getName() {
        return definition.name();
    }

    @Override
    public String getDescription() {
        return definition.description();
    }

    @Override
    public Map<String, Object> getParameters() {
        return parameters;
    }

    @Override
    public boolean isReadOnly() {
        // 只有 GET 不产生副作用，可在 Plan Mode 等受限模式下执行。
        return "GET".equals(definition.httpMethod());
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        Map<String, Object> input = param.getInput();
        Set<String> placeholders = placeholderNames(definition.urlTemplate());

        List<String> missing = placeholders.stream()
                .filter(name -> input.get(name) == null)
                .toList();
        if (!missing.isEmpty()) {
            return Mono.just(ToolResultBlock.error("缺少必填参数: " + String.join(", ", missing)));
        }

        Map<String, Object> pathVariables = new HashMap<>();
        Map<String, Object> extra = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            if (placeholders.contains(entry.getKey())) {
                pathVariables.put(entry.getKey(), entry.getValue());
            } else {
                extra.put(entry.getKey(), entry.getValue());
            }
        }

        HttpMethod method = HttpMethod.valueOf(definition.httpMethod());
        boolean queryStyle = HttpMethod.GET.equals(method) || HttpMethod.DELETE.equals(method);

        URI uri;
        try {
            UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(definition.urlTemplate());
            if (queryStyle) {
                extra.forEach(builder::queryParam);
            }
            uri = builder.build().expand(pathVariables).encode().toUri();
        } catch (RuntimeException e) {
            return Mono.just(ToolResultBlock.error("URL 模板渲染失败: " + e.getMessage()));
        }

        WebClient.RequestBodySpec spec = webClient.method(method).uri(uri);
        definition.headers().forEach(spec::header);
        if (!queryStyle) {
            spec.bodyValue(extra);
        }

        return spec.exchangeToMono(response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(body -> {
                            String text = truncate(body);
                            if (response.statusCode().is2xxSuccessful()) {
                                return ToolResultBlock.text(text);
                            }
                            return ToolResultBlock.error(
                                    "HTTP " + response.statusCode().value() + ": " + text);
                        }))
                .timeout(Duration.ofMillis(definition.timeoutMs()))
                .onErrorResume(error -> {
                    log.warn("[tool] 自定义 HTTP 工具调用失败：name={}，url={}，error={}",
                            definition.name(), uri, error.toString());
                    return Mono.just(ToolResultBlock.error("调用失败: " + error.getMessage()));
                });
    }

    /** 提取模板中的占位符名称。 */
    private static Set<String> placeholderNames(String template) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER.matcher(template == null ? "" : template);
        while (matcher.find()) {
            names.add(matcher.group(1).trim());
        }
        return names;
    }

    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_RESPONSE_CHARS) {
            return text;
        }
        return text.substring(0, MAX_RESPONSE_CHARS) + "\n...(响应已截断)";
    }
}
