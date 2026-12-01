package io.springperf.webtest.dynamic;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * 动态注册的 filter：响应头值来自 {@code FilterRegistration#setInitParameter}。
 * <p>
 * 只有 {@code filter.init()} 真的被调用，init-param 才能读到；header 为空即证明初始化链路断了。
 * </p>
 */
public class DynHeaderFilter implements Filter {

    private String headerValue;

    @Override
    public void init(FilterConfig filterConfig) {
        this.headerValue = filterConfig.getInitParameter("headerValue");
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        ((HttpServletResponse) response).setHeader("X-Dyn-Filter", headerValue);
        // 与 DynBeforeFilter 用 addHeader 写同一个 header：header 列表同时证明「两者都执行了」与「谁先执行」
        // （setHeader 会被后者覆盖，链首 filter 漏执行时断言仍然通过）
        ((HttpServletResponse) response).addHeader("X-Chain-Trace", "after");
        chain.doFilter(request, response);
    }

    @Override
    public void destroy() {
    }
}
