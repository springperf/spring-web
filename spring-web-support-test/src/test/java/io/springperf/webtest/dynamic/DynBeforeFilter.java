package io.springperf.webtest.dynamic;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * {@code isMatchAfter=false} 的动态 filter：与 {@link DynHeaderFilter} 往同一个 header 追加值， header 列表 {@code [before, after]}
 * 同时证明「两者都执行了」和「链首在前」。
 */
public class DynBeforeFilter implements Filter {

    @Override
    public void init(FilterConfig filterConfig) {
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        ((HttpServletResponse) response).addHeader("X-Chain-Trace", "before");
        chain.doFilter(request, response);
    }

    @Override
    public void destroy() {
    }
}
