package io.springperf.web.http;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpHeaders;

/**
 * 请求头读取工具：对标准 {@link NettyServerHttpRequest} 直接读取 Netty 原始 headers，
 * 避免仅为了取 Cookie/Accept/Accept-Language 等少量头而物化 Spring {@link HttpHeaders} +
 * {@link NettyHttpHeadersAdapter} 两层包装。
 * <p>
 * 其余请求实现（转发包装、测试替身、自定义 WebServerHttpRequest）仍走原 {@link WebServerHttpRequest#getHeaders()}，
 * 保持既有容错与可写视图语义。
 * </p>
 */
public final class WebRequestHeaders {

    private WebRequestHeaders() {
    }

    public static String getFirst(WebServerHttpRequest request, String name) {
        NettyServerHttpRequest netty = unwrap(request);
        if (netty != null) {
            return netty.getRawHeader(name);
        }
        if (request == null) {
            return null;
        }
        HttpHeaders headers = request.getHeaders();
        return headers != null ? headers.getFirst(name) : null;
    }

    public static List<String> getAll(WebServerHttpRequest request, String name) {
        NettyServerHttpRequest netty = unwrap(request);
        if (netty != null) {
            return netty.getRawHeaderValues(name);
        }
        if (request == null) {
            return null;
        }
        HttpHeaders headers = request.getHeaders();
        return headers != null ? headers.get(name) : null;
    }

    public static Set<String> names(WebServerHttpRequest request) {
        NettyServerHttpRequest netty = unwrap(request);
        if (netty != null) {
            return netty.getRawHeaderNames();
        }
        if (request == null) {
            return null;
        }
        HttpHeaders headers = request.getHeaders();
        if (headers == null) {
            return null;
        }
        // Spring 7 移除了 HttpHeaders.keySet()，改用 headerSet() 收集头名。
        Set<String> names = new LinkedHashSet<>();
        for (Map.Entry<String, List<String>> entry : headers.headerSet()) {
            names.add(entry.getKey());
        }
        return names;
    }

    private static NettyServerHttpRequest unwrap(WebServerHttpRequest request) {
        WebServerHttpRequest current = request;
        while (current instanceof WebServerHttpRequestWrapper) {
            current = ((WebServerHttpRequestWrapper) current).getRequest();
        }
        return current instanceof NettyServerHttpRequest ? (NettyServerHttpRequest) current : null;
    }
}
