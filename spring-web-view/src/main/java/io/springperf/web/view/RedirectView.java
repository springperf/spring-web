package io.springperf.web.view;

import io.springperf.web.context.ApplicationProperties;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.mapping.route.PathPatternRouter;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.util.WebUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RedirectView implements View {

    /**
     * 白名单配置串 → 解析后的 host 集合。
     * <p>
     * 解析结果只依赖配置串本身，与请求无关，因此可跨请求、跨实例复用。以配置串为键也天然支持配置热更新：值变了就是另一个键，重新解析；旧键留着也不影响正确性。
     * </p>
     */
    private static final ConcurrentMap<String, Set<String>> ALLOWED_HOSTS_CACHE = new ConcurrentHashMap<>();

    /** 正常只有一个取值；上限仅防御「按租户/环境拼接出大量不同配置串」导致的无界增长，超出后不缓存但仍正确解析。 */
    private static final int MAX_CACHED_ALLOWED_HOSTS = 8;

    /**
     * {@code redirect:/orders/{id}} 的 URI 模板变量。变量名限定为 URI 模板的合法字符集（字母、数字、{@code _ . -}），
     * 避免把 {@code /orders/{a b}} 这类含空白的字面花括号当成变量名去查模型。
     */
    private static final Pattern URI_TEMPLATE_VARIABLE = Pattern.compile("\\{([A-Za-z0-9_.-]+)\\}");

    private final String redirectUrl;
    private final HttpStatusCode status;

    public RedirectView(String redirectUrl) {
        this(redirectUrl, HttpStatus.FOUND);
    }

    /** 允许调用方（如 ModelAndView）指定 301/307 等重定向状态码，覆盖默认的 302。 */
    public RedirectView(String redirectUrl, HttpStatusCode status) {
        this.redirectUrl = redirectUrl;
        this.status = status != null ? status : HttpStatus.FOUND;
    }

    @Override
    public void render(Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp) throws Exception {
        resp.setStatusCode(status);
        Map<String, ?> queryModel = model;
        String target = redirectUrl;
        if (redirectUrl.indexOf('{') >= 0) {
            Set<String> expandedNames = new LinkedHashSet<>();
            Matcher matcher = URI_TEMPLATE_VARIABLE.matcher(redirectUrl);
            StringBuffer expanded = new StringBuffer(redirectUrl.length() + 16);
            // 模板变量可能落在 path / query / fragment，三者编码规则不同：
            // query 位置若按 path segment 编码，& 与 = 不会被转义，值里的内容会变成新参数。
            int queryStart = redirectUrl.indexOf('?');
            int fragmentStart = redirectUrl.indexOf('#');
            while (matcher.find()) {
                String name = matcher.group(1);
                Object value = model != null ? model.get(name) : null;
                // render 契约保证 req 非空；只防御没有 RequestContext 的请求（测试/自建实现）
                if (value == null && req.getRequestContext() != null) {
                    Map<String, String> uriVariables = PathPatternRouter.getUriVariableMap(req);
                    value = uriVariables != null ? uriVariables.get(name) : null;
                }
                if (value == null) {
                    // 没有可用取值时保留原文，避免把 {id} 变成空段或误伤字面花括号
                    matcher.appendReplacement(expanded, Matcher.quoteReplacement(matcher.group()));
                    continue;
                }
                String raw = value.toString();
                String encoded;
                if (fragmentStart >= 0 && matcher.start() > fragmentStart) {
                    encoded = UriUtils.encodeFragment(raw, StandardCharsets.UTF_8);
                } else if (queryStart >= 0 && matcher.start() > queryStart) {
                    encoded = encodeQueryParam(raw);
                } else {
                    encoded = UriUtils.encodePathSegment(raw, StandardCharsets.UTF_8);
                }
                matcher.appendReplacement(expanded, Matcher.quoteReplacement(encoded));
                expandedNames.add(name);
            }
            matcher.appendTail(expanded);
            target = expanded.toString();
            if (!expandedNames.isEmpty() && model != null) {
                // 已被路径/query 模板消费的变量不再重复拼到 query（Spring MVC 的 redirect 语义）
                Map<String, Object> copy = new LinkedHashMap<>(model);
                copy.keySet().removeAll(expandedNames);
                queryModel = copy;
            }
        }
        String location = buildLocation(target, req);
        String query = buildQueryString(queryModel);
        if (!query.isEmpty()) {
            // query 必须落在 fragment 之前：/#section?a=1 里的 ?a=1 属于 fragment，浏览器不会发给服务器。
            // 判断「是否已有 query」也只数 fragment 之前的部分（stripFragment 已按 '#' 截断），避免 fragment 里的 ? 误判成已有 query。
            String beforeFragment = WebUtils.stripFragment(location);
            location = beforeFragment + (beforeFragment.indexOf('?') >= 0 ? "&" : "?") + query
                    + WebUtils.fragmentPart(location);
        }
        resp.getHeaders().set(HttpHeaders.LOCATION, location);
    }

    private static String buildLocation(String url, WebServerHttpRequest req) {
        if (isExternalTarget(url)) {
            Set<String> allowedHosts = allowedHosts(req);
            if (!allowedHosts.isEmpty() && !isAllowedHost(url, allowedHosts)) {
                throw new IllegalArgumentException(
                        "Redirect target host is not allowed by '" + ViewProperties.REDIRECT_HOSTS + "': " + url);
            }
            return url;
        }
        String cp = req.getWebContext().getContextPath();
        if (url.startsWith("/")) {
            return cp + url;
        }
        return cp + "/" + url;
    }

    /** http(s) 绝对 URL 与 {@code //host} 协议相对 URL 都是外部目标；其余一律按站内相对路径处理。 */
    private static boolean isExternalTarget(String url) {
        return url.startsWith("http://") || url.startsWith("https://") || url.startsWith("//");
    }

    /** 未配置白名单时不限制外部目标，保持既有行为；配置后仅放行列表内的 host。 */
    private static Set<String> allowedHosts(WebServerHttpRequest req) {
        WebContext wc = req.getWebContext();
        ApplicationProperties props = wc != null ? wc.getProps() : null;
        String raw = props != null ? props.get(ViewProperties.REDIRECT_HOSTS, null) : null;
        if (raw == null || isBlank(raw)) {
            return Collections.emptySet();
        }
        Set<String> cached = ALLOWED_HOSTS_CACHE.get(raw);
        if (cached != null) {
            return cached;
        }
        Set<String> parsed = parseAllowedHosts(raw);
        if (parsed.isEmpty()) {
            // 只含空白项（如 ","）时等价于未配置，不必占用缓存
            return Collections.emptySet();
        }
        Set<String> hosts = Collections.unmodifiableSet(parsed);
        if (ALLOWED_HOSTS_CACHE.size() >= MAX_CACHED_ALLOWED_HOSTS) {
            return hosts;
        }
        Set<String> winner = ALLOWED_HOSTS_CACHE.putIfAbsent(raw, hosts);
        return winner != null ? winner : hosts;
    }

    private static Set<String> parseAllowedHosts(String raw) {
        Set<String> hosts = new LinkedHashSet<>();
        for (String item : raw.split(",")) {
            String host = item.trim().toLowerCase(Locale.ROOT);
            if (!host.isEmpty()) {
                hosts.add(host);
            }
        }
        return hosts;
    }

    /**
     * 手写判空：{@code trim()} 在存在首尾空白时会新建字符串，而这里每请求都要判断一次。
     * <p>
     * 判定范围与 {@link String#trim()} 保持一致（只把 {@code <= '\u0020'} 视为空白），避免出现「某些不可见字符以前算配置、现在算未配置」的行为漂移。
     * </p>
     */
    private static boolean isBlank(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) > ' ') {
                return false;
            }
        }
        return true;
    }

    private static boolean isAllowedHost(String url, Set<String> allowedHosts) {
        String host = extractHost(url);
        return host != null && allowedHosts.contains(host.toLowerCase(Locale.ROOT));
    }

    private static String extractHost(String url) {
        try {
            // 协议相对 URL 需补 scheme 才能被 URI 解析
            URI uri = URI.create(url.startsWith("//") ? "https:" + url : url);
            return uri.getHost();
        } catch (IllegalArgumentException ex) {
            // 畸形 URL 一律视为不允许，避免绕过白名单
            return null;
        }
    }

    private static String buildQueryString(Map<String, ?> model) {
        if (model == null || model.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, ?> entry : model.entrySet()) {
            Object value = entry.getValue();
            if (value == null || entry.getKey() == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("&");
            }
            sb.append(encodeQueryParam(entry.getKey())).append("=").append(encodeQueryParam(value.toString()));
        }
        return sb.toString();
    }

    /**
     * query 参数按 {@code QUERY_PARAM} 规则编码：{@code &} / {@code =} 必须转义（否则会把值拆成新参数）， 空格编码为 {@code %20} 而非 {@code +}。
     * <p>
     * 不用 {@code java.net.URLEncoder}：它是 {@code application/x-www-form-urlencoded} 的编码器，语义与本处不同。
     * </p>
     */
    private static String encodeQueryParam(String value) {
        return UriUtils.encodeQueryParam(value, StandardCharsets.UTF_8);
    }
}
