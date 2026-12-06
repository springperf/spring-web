package io.springperf.web.view.exchange;

import io.springperf.web.http.WebServerHttpRequest;
import org.springframework.http.HttpHeaders;
import org.thymeleaf.web.IWebRequest;

import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基于框架 {@link WebServerHttpRequest} 的 {@link IWebRequest} 适配（零 Servlet 依赖）。
 * <p>
 * Cookie 能力默认空实现；Servlet 场景可覆写 {@link #containsCookie} 等方法补齐。
 * </p>
 *
 * @since 3.5.7
 */
public class PerfWebRequest implements IWebRequest {

    private static final String[] EMPTY_STRING_ARRAY = new String[0];

    protected final WebServerHttpRequest nativeReq;
    protected final String contextPath;

    public PerfWebRequest(WebServerHttpRequest nativeReq, String contextPath) {
        this.nativeReq = nativeReq;
        this.contextPath = contextPath;
    }

    @Override
    public String getMethod() {
        return nativeReq.getMethodValue();
    }

    @Override
    public String getScheme() {
        URI uri = nativeReq.getURI();
        return uri != null && uri.getScheme() != null ? uri.getScheme() : "http";
    }

    @Override
    public String getServerName() {
        URI uri = nativeReq.getURI();
        return uri != null && uri.getHost() != null ? uri.getHost() : "localhost";
    }

    @Override
    public Integer getServerPort() {
        URI uri = nativeReq.getURI();
        if (uri != null && uri.getPort() > 0) {
            return uri.getPort();
        }
        // core 的 getURI() 已按 Forwarded / X-Forwarded-Proto / SslHandler 确定 scheme，
        // 无显式端口时须按 scheme 取默认端口，否则 https 站点上 @{...} 会生成 :80 的错误绝对 URL
        return "https".equalsIgnoreCase(getScheme()) ? 443 : 80;
    }

    @Override
    public String getApplicationPath() {
        return contextPath;
    }

    @Override
    public String getPathWithinApplication() {
        return nativeReq.getPath();
    }

    @Override
    public String getQueryString() {
        // getURI() 由 WebServerHttpRequest 声明为非空（见其 @NonNull 契约）；getRawQuery() 无查询串时为 null
        return nativeReq.getURI().getRawQuery();
    }

    @Override
    public boolean containsHeader(String name) {
        // Spring 7 移除了 HttpHeaders.containsKey，改用 getFirst(...) != null（两版本通用）
        return nativeReq.getHeaders().getFirst(name) != null;
    }

    @Override
    public int getHeaderCount() {
        return nativeReq.getHeaders().size();
    }

    @Override
    public Set<String> getAllHeaderNames() {
        // Spring 7 移除了 HttpHeaders.keySet，改用 headerSet()（两版本签名一致）
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, List<String>> e : nativeReq.getHeaders().headerSet()) {
            names.add(e.getKey());
        }
        return names;
    }

    @Override
    public Map<String, String[]> getHeaderMap() {
        HttpHeaders headers = nativeReq.getHeaders();
        Map<String, String[]> result = new HashMap<>(headers.size());
        for (Map.Entry<String, List<String>> entry : headers.headerSet()) {
            List<String> values = entry.getValue();
            result.put(entry.getKey(), values != null ? values.toArray(new String[0]) : new String[0]);
        }
        return result;
    }

    @Override
    public String[] getHeaderValues(String name) {
        List<String> values = nativeReq.getHeaders().get(name);
        return values != null ? values.toArray(new String[0]) : EMPTY_STRING_ARRAY;
    }

    @Override
    public boolean containsParameter(String name) {
        return nativeReq.getParameterMap().containsKey(name);
    }

    @Override
    public int getParameterCount() {
        return nativeReq.getParameterMap().size();
    }

    @Override
    public Set<String> getAllParameterNames() {
        return nativeReq.getParameterMap().keySet();
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        Map<String, String[]> cached = nativeReq.getParameterMapArray();
        if (cached != null) {
            // 与 PerfHttpServletRequest 对齐：复用请求级缓存的不可修改 Map 及其值数组，避免每视图复制
            return cached;
        }
        Map<String, String[]> map = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : nativeReq.getParameterMap().entrySet()) {
            List<String> values = entry.getValue();
            map.put(entry.getKey(), values != null ? values.toArray(new String[0]) : EMPTY_STRING_ARRAY);
        }
        return map;
    }

    @Override
    public String[] getParameterValues(String name) {
        // 不能惰性构建 getParameterMapArray()（会为全部参数建 HashMap + 值数组）：冷请求单参数访问实测
        // +114B/op、约 +1.8% CPU，故此处保留按需复制单参数值，仅缺失值复用共享空数组。
        List<String> values = nativeReq.getParameterMap().get(name);
        return values != null ? values.toArray(new String[0]) : EMPTY_STRING_ARRAY;
    }

    @Override
    public boolean containsCookie(String name) {
        return false;
    }

    @Override
    public int getCookieCount() {
        return 0;
    }

    @Override
    public Set<String> getAllCookieNames() {
        return Collections.emptySet();
    }

    @Override
    public Map<String, String[]> getCookieMap() {
        return Collections.emptyMap();
    }

    @Override
    public String[] getCookieValues(String name) {
        return new String[0];
    }
}
