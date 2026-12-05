package io.springperf.web.core.filter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

/**
 * 嵌套派发（FORWARD / INCLUDE）使用的 filter 链。异步结果链走 {@link AsyncFilterChain}（链对象可缓存、状态在请求上）。
 * <p>
 * 索引是本次派发局部的：外层 REQUEST 链的索引已经在执行中，若共用 {@code request.filterIndex}，内层链会从外层的当前位置继续，导致后续 filter 被跳过或重复执行。每次派发新建本链，索引从 0
 * 开始。
 * </p>
 */
public class LocalFilterChain implements FilterChain {

    private final List<WebFilter> filters;

    private final FilterChain terminal;

    private int index;

    /** 自定义末端：FORWARD/INCLUDE 按请求上的 MappingResult 进入 handler。FORWARD/INCLUDE 为低频路径，索引与链项随本次派发生存。 */
    public LocalFilterChain(List<WebFilter> filters, FilterChain terminal) {
        this(filters, terminal, true);
    }

    /** 调用方持有新建且不再修改的私有列表时避免二次复制。 */
    static LocalFilterChain usingOwnedFilters(List<WebFilter> ownedFilters, FilterChain terminal) {
        return new LocalFilterChain(ownedFilters, terminal, false);
    }

    private LocalFilterChain(List<WebFilter> filters, FilterChain terminal, boolean copyFilters) {
        this.filters = copyFilters ? Collections.unmodifiableList(new ArrayList<>(filters)) : filters;
        this.terminal = terminal;
    }

    @Override
    public void doFilter(WebServerHttpRequest request, WebServerHttpResponse response) throws Exception {
        if (index < filters.size()) {
            WebFilter next = filters.get(index++);
            next.doFilter(request, response, this);
        } else {
            terminal.doFilter(request, response);
        }
    }
}
