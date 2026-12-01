package io.springperf.webtest.dynamic;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletResponse;

import java.io.IOException;

/** 按 init-param 写响应头的动态 filter，用于验证 FORWARD / REQUEST 映射各自生效的范围。 */
public class DynDispatchFilter implements Filter {

    private String header;

    private String value;

    @Override
    public void init(FilterConfig filterConfig) {
        this.header = filterConfig.getInitParameter("header");
        this.value = filterConfig.getInitParameter("value");
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        ((HttpServletResponse) response).setHeader(header, value);
        chain.doFilter(request, response);
    }

    @Override
    public void destroy() {
    }
}
