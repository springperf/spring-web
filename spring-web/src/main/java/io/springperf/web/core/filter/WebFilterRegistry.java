package io.springperf.web.core.filter;

import io.springperf.web.context.WebComponentContainer;
import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.mapping.MappingResult;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.util.support.ContainmentResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class WebFilterRegistry extends WebComponentContainer {

    protected final List<WebFilterRegistration> registrations = new ArrayList<>();

    private final DispatcherHandler dispatcherHandler;
    /**
     * 预计算的全量 filter 列表（无路由匹配时使用）。
     * 无 include/exclude 的 filter 直接放入，有路径规则的包装为
     * {@link RuntimeMappingWebFilter} 由其在 doFilter 中运行时匹配。
     */
    private final List<WebFilter> allFilters = new ArrayList<>();

    /**
     * 异步结果链的全量 filter 列表（无匹配路由时使用）。与 {@link #allFilters} 在同一次 init 中构建；声明为不可变列表，异步派发时零拷贝读取。
     */
    private List<WebFilter> allAsyncFilters = Collections.emptyList();

    /** 无匹配路由时复用的异步链；构造期建好空链，保证 init 前调用也有可用链。 */
    private AsyncFilterChain unmatchedAsyncChain;

    private final DefaultFilterChain unmatchedChain;

    public WebFilterRegistry(DispatcherHandler dispatcherHandler) {
        this.dispatcherHandler = dispatcherHandler;
        unmatchedChain = new DefaultFilterChain(dispatcherHandler, allFilters);
        unmatchedAsyncChain = new AsyncFilterChain(dispatcherHandler, Collections.emptyList());
        autoRegisterWebComponent(WebFilterRegistration.class);
        autoRegisterWebComponent(WebFilter.class, this::wrapFilterToRegistration);
    }

    protected WebFilterRegistration wrapFilterToRegistration(WebFilter filter) {
        return new WebFilterRegistration(filter);
    }

    @Override
    public void initComponentPhase3() throws Exception {
        super.initComponentPhase3();
        initRealComponentList(registrations, WebFilterRegistration.class);
        initAllFilters();
    }

    /**
     * 预计算全量 filter 列表（无路由匹配时使用）。
     * 无路径规则的 filter 直接放入（永远匹配），
     * 有路径规则的包装为 {@link RuntimeMappingWebFilter} 运行时按请求路径匹配。
     */
    protected void initAllFilters() {
        allFilters.clear();
        List<WebFilter> filters = new ArrayList<>(registrations.size());
        List<WebFilter> asyncFilters = new ArrayList<>(registrations.size());
        for (WebFilterRegistration registration : registrations) {
            WebFilter filter = registration.getFilter();
            boolean pathMapped = !registration.getIncludePatterns().isEmpty()
                    || !registration.getExcludePatterns().isEmpty();
            // 同一个 registration 可同时参与 REQUEST 与异步链，但包装实例各自独立（无状态，仅持路径规则）。
            WebFilter runtimeView = pathMapped ? new RuntimeMappingWebFilter(registration) : null;
            if (filter.runOnRequestDispatch()) {
                filters.add(runtimeView != null ? runtimeView : filter);
            }
            if (filter.runOnAsyncResultDispatch()) {
                asyncFilters.add(runtimeView != null ? runtimeView : filter);
            }
        }
        this.allFilters.addAll(filters);
        this.allAsyncFilters = Collections.unmodifiableList(asyncFilters);
        this.unmatchedAsyncChain = new AsyncFilterChain(dispatcherHandler, this.allAsyncFilters);
    }

    /**
     * 执行 REQUEST 主链。保持原有的按路由缓存链结构，完成后固定调用 {@link io.springperf.web.core.DispatcherHandler#handleAfterFilter}。
     */
    public void doFilter(WebServerHttpRequest request, WebServerHttpResponse response) throws Exception {
        resolveFilterChain(request).doFilter(request, response);
    }

    /**
     * 执行 FORWARD / INCLUDE / Servlet ASYNC 内层链：每次新建局部索引链，避免与外层 REQUEST 链共用 filterIndex； 末端仍按请求上的 MappingResult 进入
     * handler。 ASYNC 指 {@code AsyncContext.dispatch(path)} 的重新映射派发，是否参与由 filter 自身的 {@code runOnServletAsyncDispatch()}
     * 决定； 框架异步结果链走 {@link #doAsyncFilter}，不经本方法。
     */
    public void doFilter(WebServerHttpRequest request, WebServerHttpResponse response, DispatcherType dispatcherType)
            throws Exception {
        DispatcherType type = dispatcherType != null ? dispatcherType : DispatcherType.REQUEST;
        List<WebFilter> filters = initFiltersForDispatch(request, type);
        if (filters == null) {
            dispatcherHandler.handleAfterFilter(request, response, MappingResult.get(request));
            return;
        }
        FilterChain end = (req, resp) -> dispatcherHandler.handleAfterFilter(req, resp, MappingResult.get(req));
        LocalFilterChain.usingOwnedFilters(filters, end).doFilter(request, response);
    }

    /**
     * 执行框架异步结果链：只挑 {@link WebFilter#runOnAsyncResultDispatch()} 为 {@code true} 的 filter，末端固定为
     * {@link DispatcherHandler#asyncDispatchBody}（异步重放不重新走 handler 映射）。与
     * {@link #doFilter(WebServerHttpRequest, WebServerHttpResponse, DispatcherType)} 分开，避免 REQUEST 主链承载异步语义。
     * <p>
     * filter 链按路由上下文预计算并缓存（与 REQUEST 链同一套三段式推断）；链对象无状态，索引在请求上独立计数，故可跨请求共享。 末端固定调用
     * {@link DispatcherHandler#asyncDispatchBody}，并发结果由末端从请求上已绑定的 {@code PerfAsyncWebRequest} 读取。
     * </p>
     */
    public void doAsyncFilter(WebServerHttpRequest request, WebServerHttpResponse response) throws Exception {
        AsyncFilterChain chain = resolveAsyncFilterChain(request);
        chain.reset(request);
        chain.doFilter(request, response);
    }

    /**
     * 解析异步结果链：按 PathMappingContext 缓存无状态链对象，无匹配路由时回退到启动期预计算的全量链。
     */
    protected AsyncFilterChain resolveAsyncFilterChain(WebServerHttpRequest request) {
        MappingResult mappingResult = MappingResult.get(request);
        if (mappingResult == null || !mappingResult.isMatched()) {
            return unmatchedAsyncChain;
        }
        PathMappingContext mappingContext = mappingResult.getMatchedContext();
        AsyncFilterChain cached = mappingContext.getCachedAsyncFilterChain();
        if (cached != null) {
            return cached;
        }
        synchronized (mappingContext) {
            cached = mappingContext.getCachedAsyncFilterChain();
            if (cached == null) {
                cached = new AsyncFilterChain(dispatcherHandler, initCachedAsyncFilters(mappingContext));
                mappingContext.setCachedAsyncFilterChain(cached);
            }
        }
        return cached;
    }

    /**
     * 三段式推断异步结果链 filter：ALWAYS 直接加入；RUNTIME 包装为 {@link RuntimeMappingWebFilter} 由执行时按请求路径匹配；NEVER 跳过。 与
     * {@link #initCachedFilters(PathMappingContext)} 对称，只是开关换成 {@link WebFilter#runOnAsyncResultDispatch()}。
     */
    protected List<WebFilter> initCachedAsyncFilters(PathMappingContext mappingContext) {
        String pathRule = mappingContext.getPathRule();
        List<WebFilter> filters = new ArrayList<>();
        for (WebFilterRegistration registration : registrations) {
            WebFilter filter = registration.getFilter();
            if (!filter.runOnAsyncResultDispatch()) {
                continue;
            }
            ContainmentResult result = registration.matchPathRuleToCached(pathRule);
            if (result == ContainmentResult.ALWAYS) {
                filters.add(filter);
            } else if (result == ContainmentResult.RUNTIME) {
                filters.add(new RuntimeMappingWebFilter(registration));
            }
        }
        return filters;
    }

    /**
     * 运行时按目标路径与派发类型选择 filter：forward/include 的 URL 匹配针对目标路径（Servlet 规范语义）。
     * 无匹配时返回 {@code null}，避免常见的无嵌套 filter 场景为委派链额外创建空列表。
     */
    private List<WebFilter> initFiltersForDispatch(WebServerHttpRequest request, DispatcherType dispatcherType) {
        List<WebFilter> filters = null;
        String path = request.getPath();
        for (WebFilterRegistration registration : registrations) {
            WebFilter filter = registration.getFilter();
            boolean runs = dispatcherType == DispatcherType.FORWARD ? filter.runOnForwardDispatch()
                    : dispatcherType == DispatcherType.INCLUDE ? filter.runOnIncludeDispatch()
                            : dispatcherType == DispatcherType.ASYNC ? filter.runOnServletAsyncDispatch()
                                    : filter.runOnRequestDispatch();
            if (runs && registration.matches(path)) {
                if (filters == null) {
                    filters = new ArrayList<>();
                }
                filters.add(filter);
            }
        }
        return filters;
    }

    /**
     * 三段式解析：按 PathMappingContext 缓存 + 运行时路径匹配。
     */
    protected DefaultFilterChain resolveFilterChain(WebServerHttpRequest request) {
        MappingResult mappingResult = MappingResult.get(request);
        if (!mappingResult.isMatched()) {
            return unmatchedChain;
        }
        PathMappingContext mappingContext = mappingResult.getMatchedContext();
        DefaultFilterChain cached = mappingContext.getCachedFilterChain();
        if (cached != null) {
            return cached;
        }

        // double-checked locking
        synchronized (mappingContext) {
            cached = mappingContext.getCachedFilterChain();
            if (cached == null) {
                List<WebFilter> filters = initCachedFilters(mappingContext);
                cached = new DefaultFilterChain(dispatcherHandler, filters);
                mappingContext.setCachedFilterChain(cached);
            }
        }
        return cached;
    }

    /**
     * 编译期三段式推断：逐 registration 判断与 mapping pathRule 的包含关系。
     * ALWAYS → 直接加入；NEVER → 跳过；RUNTIME → 包装为 RuntimeMappingWebFilter。
     */
    protected List<WebFilter> initCachedFilters(PathMappingContext mappingContext) {
        String pathRule = mappingContext.getPathRule();
        List<WebFilter> filters = new ArrayList<>();
        for (WebFilterRegistration registration : registrations) {
            if (!registration.getFilter().runOnRequestDispatch()) {
                continue;
            }
            ContainmentResult result = registration.matchPathRuleToCached(pathRule);
            if (result == ContainmentResult.ALWAYS) {
                filters.add(registration.getFilter());
            } else if (result == ContainmentResult.RUNTIME) {
                filters.add(new RuntimeMappingWebFilter(registration));
            }
            // NEVER → skip
        }
        return filters;
    }
}
