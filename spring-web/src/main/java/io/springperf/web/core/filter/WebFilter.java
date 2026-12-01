package io.springperf.web.core.filter;

import io.springperf.web.context.WebComponent;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

/**
 * Contract for request interception in the filter chain.
 * <p>
 * {@code WebFilter} is the reactive-style counterpart to {@link io.springperf.web.core.interceptor.HandlerInterceptor}.
 * Unlike interceptors which are tied to handler method invocation, filters operate at a lower level and can
 * short-circuit the entire request processing pipeline, including static resource serving and error pages.
 * </p>
 * <p>
 * Filters are ordered via {@link #getOrder()}. A filter may call {@link FilterChain#doFilter} to pass control to the
 * next filter in the chain, or bypass it to terminate the request early (e.g., for security checks or request
 * transformation).
 * </p>
 *
 * @since 1.0.0
 *
 * @see FilterChain
 * @see io.springperf.web.core.interceptor.HandlerInterceptor
 */
public interface WebFilter extends WebComponent {

    int defaultOrder = 0;

    /**
     * Process the request and optionally delegate to the next filter.
     *
     * @param request
     *            the incoming HTTP request
     * @param response
     *            the outgoing HTTP response
     * @param chain
     *            the filter chain to pass control to the next filter
     *
     * @throws Exception
     *             if processing fails
     */
    void doFilter(WebServerHttpRequest request, WebServerHttpResponse response, FilterChain chain) throws Exception;

    @Override
    default int getOrder() {
        return defaultOrder;
    }

    /**
     * 是否参与初次 REQUEST 过滤链。框架原生 {@code WebFilter} 默认参与。
     */
    default boolean runOnRequestDispatch() {
        return true;
    }

    /**
     * 是否参与 FORWARD 派发的过滤链。默认不参与。
     */
    default boolean runOnForwardDispatch() {
        return false;
    }

    /**
     * 是否参与 INCLUDE 派发的过滤链。默认不参与。
     */
    default boolean runOnIncludeDispatch() {
        return false;
    }

    /**
     * 是否参与框架异步结果链（Callable / DeferredResult 完成后的结果写回）。
     * <p>
     * 这是框架自有语义，末端固定为结果写回，不重新做 handler 映射；原生 {@code WebFilter} 默认不参与，Servlet Filter 适配器默认参与。 与
     * {@link #runOnServletAsyncDispatch()} 是两个独立语义，不要互相替代。
     * </p>
     */
    default boolean runOnAsyncResultDispatch() {
        return false;
    }

    /**
     * 是否参与 Servlet {@code AsyncContext.dispatch(path)} 派发的过滤链。
     * <p>
     * 该派发会重新映射目标 handler，末端是正常 handler 处理；原生 {@code WebFilter} 默认不参与，Servlet Filter 适配器按声明的 {@code dispatcherTypes} 决定。
     * </p>
     */
    default boolean runOnServletAsyncDispatch() {
        return false;
    }
}
