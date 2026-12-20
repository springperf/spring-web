package io.springperf.web.support.servlet.filter;

import io.springperf.web.context.LifecycleWebComponent;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.filter.FilterChain;
import io.springperf.web.core.filter.WebFilter;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.PerfHttpServletRequest;
import io.springperf.web.support.servlet.PerfHttpServletResponse;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.support.servlet.context.PerfServletContext;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public class FilterWrapper implements WebFilter, LifecycleWebComponent {

    protected jakarta.servlet.Filter filter;

    protected int order;

    private volatile boolean initialized;

    /** 动态注册时显式给定的组件名（{@code null} → 按实例身份自动分配）。 */
    private final String explicitName;

    /** 动态注册时显式给定的 init parameters（{@code null} → 从 {@code @WebFilter} 解析）。 */
    private final Map<String, String> explicitInitParams;

    /**
     * 该 Servlet Filter 声明的派发类型（core 枚举）；由适配层从 {@code @WebFilter} 或动态映射写入。 默认等价于 Servlet 规范默认 {@code {REQUEST}}。ERROR
     * 在该框架永不派发，集合里出现它也只会让对应开关为 false（无 ERROR 开关）。
     */
    private Set<io.springperf.web.core.filter.DispatcherType> dispatcherTypes = EnumSet
            .of(io.springperf.web.core.filter.DispatcherType.REQUEST);

    /**
     * 是否参与框架异步结果链（Callable / DeferredResult 完成后写回结果）。Servlet Filter 适配默认 true；动态注册的同一底层 Filter 会由适配层生成专用异步视图，
     * 其他视图关闭此开关，避免同一实例重复执行。
     */
    private volatile boolean asyncResultDispatchEnabled = true;

    /** 是否参与 Servlet {@code AsyncContext.dispatch(path)} 派发；由声明的 dispatcherTypes 决定，默认只声明 REQUEST。 */
    private volatile boolean servletAsyncDispatchEnabled = true;

    public FilterWrapper(jakarta.servlet.Filter filter) {
        this(filter, WebFilter.defaultOrder, null, null);
    }

    public FilterWrapper(jakarta.servlet.Filter filter, int order) {
        this(filter, order, null, null);
    }

    /**
     * 动态注册（{@code ServletContext#addFilter}）用构造器：组件名与 init-param 来自 {@code FilterRegistration}，而不是注解。
     * <p>
     * 动态项恒追加到链尾（Phase3 之后不再排序），因此 order 取默认值，不再暴露"可调顺序"的假象。
     * </p>
     */
    public FilterWrapper(jakarta.servlet.Filter filter, String componentName, Map<String, String> initParams) {
        this(filter, WebFilter.defaultOrder, componentName, initParams);
    }

    /**
     * 动态注册（{@code ServletContext#addFilter}）用构造器：组件名与 init-param 来自 {@code FilterRegistration}，而不是注解。
     */
    public FilterWrapper(jakarta.servlet.Filter filter, int order, String componentName,
            Map<String, String> initParams) {
        this.filter = filter;
        this.order = order;
        this.explicitName = componentName;
        this.explicitInitParams = initParams == null ? null
                : Collections.unmodifiableMap(new java.util.LinkedHashMap<>(initParams));
    }

    @Override
    public void initWithWebContext(WebContext webContext) {
        if (!initialized) {
            initialized = true;
            PerfServletContext servletCtx = webContext.getWebComponent(PerfServletContext.class);
            String filterName = getComponentName();
            jakarta.servlet.FilterConfig filterConfig = new PerfFilterConfig(filterName, servletCtx,
                    resolveInitParams());
            try {
                filter.init(filterConfig);
            } catch (jakarta.servlet.ServletException e) {
                throw new RuntimeException("Failed to init filter: " + filterName, e);
            }
        }
    }

    /**
     * 解析 Filter 的 init-param：
     * <ol>
     * <li>从 {@link jakarta.servlet.annotation.WebFilter#initParams()} 读取</li>
     * <li>兜底空 Map</li>
     * </ol>
     */
    protected Map<String, String> resolveInitParams() {
        if (explicitInitParams != null) {
            return explicitInitParams;
        }
        jakarta.servlet.annotation.WebFilter webFilter = AnnotatedElementUtils.findMergedAnnotation(filter.getClass(),
                jakarta.servlet.annotation.WebFilter.class);
        if (webFilter == null) {
            return Collections.emptyMap();
        }
        jakarta.servlet.annotation.WebInitParam[] initParams = webFilter.initParams();
        if (initParams == null || initParams.length == 0) {
            return Collections.emptyMap();
        }
        Map<String, String> result = new java.util.HashMap<>(initParams.length);
        for (jakarta.servlet.annotation.WebInitParam param : initParams) {
            result.put(param.name(), param.value());
        }
        return result;
    }

    public int getOrder() {
        return order;
    }

    /** 由适配层写入 Servlet Filter 声明的派发类型（core 枚举）。 */
    public void setDispatcherTypes(Set<io.springperf.web.core.filter.DispatcherType> types) {
        this.dispatcherTypes = types == null || types.isEmpty() ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(types));
    }

    /** 由适配层控制是否参与框架异步结果链。 */
    public void setAsyncResultDispatchEnabled(boolean enabled) {
        this.asyncResultDispatchEnabled = enabled;
    }

    /** 由适配层控制是否参与 Servlet ASYNC 派发；异步结果链专用视图需要关闭它，避免 REQUEST/ASYNC 视图重复执行。 */
    public void setServletAsyncDispatchEnabled(boolean enabled) {
        this.servletAsyncDispatchEnabled = enabled;
    }

    @Override
    public boolean runOnRequestDispatch() {
        return dispatcherTypes.contains(io.springperf.web.core.filter.DispatcherType.REQUEST);
    }

    @Override
    public boolean runOnForwardDispatch() {
        return dispatcherTypes.contains(io.springperf.web.core.filter.DispatcherType.FORWARD);
    }

    @Override
    public boolean runOnIncludeDispatch() {
        return dispatcherTypes.contains(io.springperf.web.core.filter.DispatcherType.INCLUDE);
    }

    /**
     * Servlet Filter 适配层默认参与框架异步结果链（原生 WebFilter 仍默认 false）——与 Servlet 声明的 dispatcherTypes 无关，异步结果链是框架自有语义，不是 Servlet
     * ASYNC 派发的等价物。 唯一例外：若该 Filter 声明的类型里除 ERROR 外没有任何可派发类型（集合为空），则视为「任何派发都不执行」，异步结果链同样跳过。
     */
    @Override
    public boolean runOnAsyncResultDispatch() {
        return asyncResultDispatchEnabled && !dispatcherTypes.isEmpty();
    }

    /**
     * Servlet ASYNC 派发严格按声明的 dispatcherTypes 决定；默认只声明 REQUEST，因此默认不参与。
     */
    @Override
    public boolean runOnServletAsyncDispatch() {
        return servletAsyncDispatchEnabled
                && dispatcherTypes.contains(io.springperf.web.core.filter.DispatcherType.ASYNC);
    }

    @Override
    public void destroyComponent() throws Exception {
        filter.destroy();
    }

    @Override
    public void doFilter(WebServerHttpRequest request, WebServerHttpResponse response, FilterChain chain)
            throws Exception {
        doFilterInternal(request, response, chain);
    }

    protected void doFilterInternal(WebServerHttpRequest request, WebServerHttpResponse response, FilterChain chain)
            throws Exception {
        ServletAdapterContext adapterContext = ServletAttribute.getAdapterContext(request.getRequestContext());
        if (adapterContext == null) {
            adapterContext = createServletAdapterContext(request, response, chain);
            ServletAttribute.setAdapterContext(request.getRequestContext(), adapterContext);
        } else if (!isChainFor(adapterContext.getFilterChain(), chain)) {
            // filter 链属于「本次派发」，不属于「本次请求」：request/response 可以复用（Servlet 要求同一请求同一个
            // ServletRequest），但链必须跟着当前派发走。复用外层 REQUEST 链会让嵌套派发里的 filter 调用
            // chain.doFilter 时把外层链继续往下推——跳过嵌套链剩下的 filter，并让外层 handler 再执行一次
            // （FORWARD 靠 MappingResult 的临时替换才看起来正确，ASYNC 则直接 "Async already started"）。
            adapterContext.setFilterChain(new PerfHttpServletFilterChain(request, response, chain));
        }
        adapterContext.rebindFrameworkRequest(request);
        adapterContext.rebindFrameworkResponse(response);
        filter.doFilter(adapterContext.getRequest(), adapterContext.getResponse(), adapterContext.getFilterChain());
    }

    /** 已有适配链是否代理了当前派发的框架链；没有（含 null、或属于外层派发）就必须重建。 */
    private static boolean isChainFor(jakarta.servlet.FilterChain cached, FilterChain current) {
        return cached instanceof PerfHttpServletFilterChain && ((PerfHttpServletFilterChain) cached).isFor(current);
    }

    protected ServletAdapterContext createServletAdapterContext(WebServerHttpRequest request,
            WebServerHttpResponse response, FilterChain chain) {
        PerfHttpServletRequest restRequest = ServletAttribute.createPerfRequest(request);
        PerfHttpServletResponse restResponse = new PerfHttpServletResponse(response);
        PerfHttpServletFilterChain filterChain = new PerfHttpServletFilterChain(request, response, chain);
        ServletAdapterContext ctx = new ServletAdapterContext(restRequest, restResponse, filterChain);
        restResponse.setAdapterContext(ctx);
        return ctx;
    }

    // C4：实例级唯一标识。同类不同实例（不同 bean 名/order/urlPattern，如 Spring Security
    // 同 filter 类的多实例）不得被 WebComponentContainer 按类名去重误杀；
    // 同一 filter 实例重复包装时仍返回同一名字，容器按名去重（保留高 order）。
    // 修复前用 System.identityHashCode：同实例 hash 稳定（满足去重），但两个【不同】实例
    // 可能碰撞同一 hash，容器误判为同实例而静默销毁低 order 者（安全过滤器被丢 = 静默
    // 安全回归）。改为 IdentityHashMap 按实例身份分配唯一递增 ID——同实例同一 ID（去重
    // 语义不变），不同实例绝不碰撞。强引用随应用生命周期、filter 数量级极小，可忽略。
    private static final Map<jakarta.servlet.Filter, String> COMPONENT_NAMES = Collections
            .synchronizedMap(new IdentityHashMap<>());

    private static final AtomicLong NEXT_INSTANCE_ID = new AtomicLong(1);

    @Override
    public String getComponentName() {
        if (explicitName != null) {
            return explicitName;
        }
        return COMPONENT_NAMES.computeIfAbsent(filter,
                f -> f.getClass().getName() + "@" + NEXT_INSTANCE_ID.getAndIncrement());
    }

    @Override
    public String toString() {
        return filter.toString();
    }
}
