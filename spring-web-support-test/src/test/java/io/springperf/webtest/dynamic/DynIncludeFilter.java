package io.springperf.webtest.dynamic;

import io.springperf.webtest.bridge.ServletBridgeTestController;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;

import java.io.IOException;

/**
 * 只映射 {@code DispatcherType.INCLUDE} 的动态 filter。
 * <p>
 * include 的目标响应被 {@code IncludeResponseWrapper} 屏蔽了 header / status / flush，所以用 request attribute 留痕： 目标 handler
 * 读到它并把值写进 body，{@code included[inc]} 即证明 INCLUDE 派发的 filter 真的跑过。
 * </p>
 */
public class DynIncludeFilter implements Filter {

    @Override
    public void init(FilterConfig filterConfig) {
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        request.setAttribute(ServletBridgeTestController.DYN_INCLUDE_MARKER, "inc");
        chain.doFilter(request, response);
    }

    @Override
    public void destroy() {
    }
}
