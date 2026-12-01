package io.springperf.web.core.filter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.async.AsyncSupportUtils;
import io.springperf.web.core.async.PerfAsyncWebRequest;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

/**
 * 异步结果链专用 filter 链，与 {@link DefaultFilterChain} 对称：持有 DispatcherHandler 与不可变 filter 列表，<b>链对象本身无状态</b>，可按路由缓存并跨请求共享。
 * <p>
 * 末端固定为 {@link DispatcherHandler#asyncDispatchBody(WebServerHttpRequest, WebServerHttpResponse)}，不像旧的局部链那样由调用方传入
 * terminal 闭包。并发结果的唯一来源是请求上已绑定的 {@code PerfAsyncWebRequest#getConcurrentResult()}（类型化属性数组读，不是
 * {@code getAttribute(String)} 的 HashMap 查找），不再二次绑定；索引推进用异步持有者上的 {@code asyncFilterIndex}，与 REQUEST 主链的
 * {@code filterIndex} 不共用槽位，同步请求也不为它占内存。
 * </p>
 */
public final class AsyncFilterChain implements FilterChain {

    private final DispatcherHandler dispatcherHandler;
    private final List<WebFilter> filters;

    public AsyncFilterChain(DispatcherHandler dispatcherHandler, List<WebFilter> filters) {
        this.dispatcherHandler = dispatcherHandler;
        this.filters = Collections.unmodifiableList(new ArrayList<>(filters));
    }

    /** 派发前复位索引：状态挂在请求已绑定的异步持有者上，不占用同步请求的字段。 */
    public void reset(WebServerHttpRequest request) {
        asyncState(request).resetAsyncFilterIndex();
    }

    @Override
    public void doFilter(WebServerHttpRequest request, WebServerHttpResponse response) throws Exception {
        int index = asyncState(request).getAsyncFilterIndexAndIncrement();
        if (index < filters.size()) {
            filters.get(index).doFilter(request, response, this);
        } else {
            dispatcherHandler.asyncDispatchBody(request, response);
        }
    }

    /**
     * 异步链的游标存在 {@link PerfAsyncWebRequest} 上：异步链必由该对象的 {@code dispatch()} 进入，故绑定必然存在； 若被手动调用而缺失绑定，直接报错，不静默退化成错误执行。
     */
    private static PerfAsyncWebRequest asyncState(WebServerHttpRequest request) {
        PerfAsyncWebRequest async = AsyncSupportUtils.getAsyncWebRequestOrNull(request);
        if (async == null) {
            throw new IllegalStateException("AsyncFilterChain requires a bound PerfAsyncWebRequest");
        }
        return async;
    }
}
