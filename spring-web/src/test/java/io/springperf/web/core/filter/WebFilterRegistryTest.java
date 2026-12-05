package io.springperf.web.core.filter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import io.springperf.web.context.ApplicationProperties;
import io.springperf.web.context.PropertiesConstant;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.async.PerfAsyncWebRequest;
import io.springperf.web.core.mapping.MappingResult;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.http.BaseWebServerHttpRequest;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.WebServerHttpResponse;

class WebFilterRegistryTest {

    private WebContext createWebContext() {
        ApplicationProperties props = mock(ApplicationProperties.class);
        when(props.get(PropertiesConstant.CONTEXT_PATH, "/")).thenReturn("/");
        WebContext wc = new WebContext(mock(DispatcherHandler.class), props);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(ctx.getBeansOfType(any())).thenReturn(Collections.emptyMap());
        wc.setCtx(ctx);
        return wc;
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private BaseWebServerHttpRequest createMockRequest() {
        BaseWebServerHttpRequest request = mock(BaseWebServerHttpRequest.class);
        when(request.getRequestContext()).thenReturn(request);
        Map attrs = new HashMap<>();
        Map<RequestAttribute<?>, Object> fastAttrs = new HashMap<>();
        when(request.getAttribute(anyString())).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(request).setAttribute(anyString(), any());
        // 异步索引现挂在 PerfAsyncWebRequest 上；按属性 type 命中，避免依赖私有常量实例
        PerfAsyncWebRequest async = mock(PerfAsyncWebRequest.class);
        when(request.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> {
            RequestAttribute<?> attr = inv.getArgument(0);
            if (attr.getType() == PerfAsyncWebRequest.class) {
                return async;
            }
            return fastAttrs.get(attr);
        });
        doAnswer(inv -> {
            fastAttrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(request).setAttribute(any(RequestAttribute.class), any());
        when(request.getFilterIndexAndIncrement()).thenReturn(0);
        AtomicInteger asyncIndex = new AtomicInteger();
        when(async.getAsyncFilterIndexAndIncrement()).thenAnswer(inv -> asyncIndex.getAndIncrement());
        doAnswer(inv -> {
            asyncIndex.set(0);
            return null;
        }).when(async).resetAsyncFilterIndex();
        return request;
    }

    @Test
    void constructor_registersNoFiltersUntilInit() {
        WebFilterRegistry registry = new WebFilterRegistry(mock(DispatcherHandler.class));

        // 构造期只登记 auto-register 的类，真正扫描 Spring 容器发生在 initWithWebContext
        assertTrue(registry.getWebComponents(WebFilter.class).isEmpty(), "构造期不应注册任何 filter");
    }

    @Test
    void doFilter_beforePhase3_noFilters_callHandleAfterFilter() throws Exception {
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);
        MappingResult mappingResult = MappingResult.notFound();

        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);

        MappingResult.set(request, mappingResult);

        registry.doFilter(request, response);
        verify(dh).handleAfterFilter(request, response, mappingResult);
    }

    @Test
    void initPhase3_withNoFilters_callHandleAfterFilterDirectly() throws Exception {
        WebContext webContext = createWebContext();
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        MappingResult mappingResult = MappingResult.notFound();

        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);

        MappingResult.set(request, mappingResult);

        registry.doFilter(request, response);
        verify(dh).handleAfterFilter(request, response, mappingResult);
    }

    @Test
    void initPhase3_withOneFilter_runsFilterThenHandleAfterFilter() throws Exception {
        WebContext webContext = createWebContext();
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);

        WebFilter filter = mock(WebFilter.class);
        when(filter.getComponentName()).thenReturn("testFilter");
        when(filter.runOnRequestDispatch()).thenReturn(true);
        doAnswer(invocation -> {
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(filter).doFilter(any(), any(), any());
        registry.registerWebComponent(new WebFilterRegistration(filter));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getFilterIndexAndIncrement()).thenReturn(0, 1);
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);

        MappingResult mr = MappingResult.notFound();
        MappingResult.set(request, mr);

        registry.doFilter(request, response);
        verify(filter).doFilter(eq(request), eq(response), any(DefaultFilterChain.class));
        verify(dh).handleAfterFilter(request, response, mr);
    }

    @Test
    void initPhase3_withMultipleFilters_runsAllInOrder() throws Exception {
        WebContext webContext = createWebContext();
        WebFilterRegistry registry = new WebFilterRegistry(mock(DispatcherHandler.class));

        WebFilter filter1 = mock(WebFilter.class);
        when(filter1.getComponentName()).thenReturn("filter1");
        WebFilter filter2 = mock(WebFilter.class);
        when(filter2.getComponentName()).thenReturn("filter2");
        // 显式不同 order：避免同名/同序时依赖 ConcurrentHashMap 迭代序造成排序不确定
        registry.registerWebComponent(new WebFilterRegistration(filter1).order(20));
        registry.registerWebComponent(new WebFilterRegistration(filter2).order(10));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        assertEquals(2, registry.registrations.size());
        assertSame(filter2, registry.registrations.get(0).getFilter());
        assertSame(filter1, registry.registrations.get(1).getFilter());
    }

    @Test
    void resolveFilterChain_cachedHit_returnsDirectly() throws Exception {
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);
        DefaultFilterChain cached = new DefaultFilterChain(mock(DispatcherHandler.class), Collections.emptyList());

        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(mappingContext.getCachedFilterChain()).thenReturn(cached);

        BaseWebServerHttpRequest request = mock(BaseWebServerHttpRequest.class);
        when(request.getPath()).thenReturn("/test");
        when(request.getRequestContext()).thenReturn(request);
        Map<RequestAttribute<?>, Object> fastAttrs = new HashMap<>();
        when(request.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> fastAttrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            fastAttrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(request).setAttribute(any(RequestAttribute.class), any());
        MappingResult.set(request, MappingResult.matched(mappingContext));

        DefaultFilterChain resolved = registry.resolveFilterChain(request);
        assertSame(cached, resolved);
    }

    @Test
    void resolveFilterChain_emptyCache_recomputesAndCaches() throws Exception {
        WebContext webContext = createWebContext();
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);
        WebFilter filter = mock(WebFilter.class);
        when(filter.getComponentName()).thenReturn("testFilter");
        registry.registerWebComponent(new WebFilterRegistration(filter));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(mappingContext.getCachedFilterChain()).thenReturn(null);
        when(mappingContext.getPathRule()).thenReturn("/test");

        BaseWebServerHttpRequest request = mock(BaseWebServerHttpRequest.class);
        when(request.getPath()).thenReturn("/test");
        when(request.getRequestContext()).thenReturn(request);
        Map<RequestAttribute<?>, Object> fastAttrs = new HashMap<>();
        when(request.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> fastAttrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            fastAttrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(request).setAttribute(any(RequestAttribute.class), any());
        MappingResult.set(request, MappingResult.matched(mappingContext));

        DefaultFilterChain resolved = registry.resolveFilterChain(request);
        assertNotNull(resolved);
        verify(mappingContext).setCachedFilterChain(any());
    }

    @Test
    void doFilter_forwardType_onlyRunsFiltersMappedToForward() throws Exception {
        WebContext webContext = createWebContext();
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);

        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        when(requestOnly.runOnRequestDispatch()).thenReturn(true);
        WebFilter forwardOnly = mock(WebFilter.class);
        when(forwardOnly.getComponentName()).thenReturn("forwardOnly");
        when(forwardOnly.runOnForwardDispatch()).thenReturn(true);
        doAnswer(invocation -> {
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(forwardOnly).doFilter(any(), any(), any());
        registry.registerWebComponent(new WebFilterRegistration(requestOnly));
        registry.registerWebComponent(new WebFilterRegistration(forwardOnly));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);
        MappingResult mr = MappingResult.notFound();
        MappingResult.set(request, mr);

        registry.doFilter(request, response, DispatcherType.FORWARD);

        verify(forwardOnly).doFilter(eq(request), eq(response), any(LocalFilterChain.class));
        verify(requestOnly, never()).doFilter(any(), any(), any());
        verify(dh).handleAfterFilter(request, response, mr);
    }

    @Test
    void doFilter_forwardWithoutMatchingFilter_callsHandleAfterFilterDirectly() throws Exception {
        WebContext webContext = createWebContext();
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);

        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        when(requestOnly.runOnRequestDispatch()).thenReturn(true);
        registry.registerWebComponent(new WebFilterRegistration(requestOnly));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);
        MappingResult mr = MappingResult.notFound();
        MappingResult.set(request, mr);

        registry.doFilter(request, response, DispatcherType.FORWARD);

        verify(requestOnly, never()).doFilter(any(), any(), any());
        verify(dh).handleAfterFilter(request, response, mr);
    }

    @Test
    void doFilter_nestedDispatch_usesLocalFilterIndex() throws Exception {
        WebContext webContext = createWebContext();
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);

        WebFilter forwardFilter = mock(WebFilter.class);
        when(forwardFilter.getComponentName()).thenReturn("forwardFilter");
        when(forwardFilter.runOnForwardDispatch()).thenReturn(true);
        doAnswer(invocation -> {
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(forwardFilter).doFilter(any(), any(), any());
        registry.registerWebComponent(new WebFilterRegistration(forwardFilter));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        BaseWebServerHttpRequest request = createMockRequest();
        // 模拟外层 REQUEST 链已推进到索引 5：内层链必须从 0 开始
        when(request.getFilterIndexAndIncrement()).thenReturn(5);
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);
        MappingResult.set(request, MappingResult.notFound());

        registry.doFilter(request, response, DispatcherType.FORWARD);

        verify(forwardFilter).doFilter(eq(request), eq(response), any(LocalFilterChain.class));
        verify(dh).handleAfterFilter(eq(request), eq(response), any(MappingResult.class));
    }

    @Test
    void doAsyncFilter_runsAsyncFiltersThenDispatcherTerminal() throws Exception {
        WebContext webContext = createWebContext();
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);

        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        when(requestOnly.runOnRequestDispatch()).thenReturn(true);
        WebFilter asyncFilter = mock(WebFilter.class);
        when(asyncFilter.getComponentName()).thenReturn("asyncFilter");
        when(asyncFilter.runOnAsyncResultDispatch()).thenReturn(true);
        doAnswer(invocation -> {
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(asyncFilter).doFilter(any(), any(), any());
        registry.registerWebComponent(new WebFilterRegistration(requestOnly));
        registry.registerWebComponent(new WebFilterRegistration(asyncFilter));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);
        MappingResult.set(request, MappingResult.notFound());

        registry.doAsyncFilter(request, response);

        verify(asyncFilter).doFilter(eq(request), eq(response), any(AsyncFilterChain.class));
        verify(requestOnly, never()).doFilter(any(), any(), any());
        verify(dh).asyncDispatchBody(request, response);
        verify(dh, never()).handleAfterFilter(any(), any(), any());
    }

    @Test
    void asyncResultAndServletAsyncSwitches_areIndependent() throws Exception {
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = new WebFilterRegistry(dh);

        WebFilter resultOnly = mock(WebFilter.class);
        when(resultOnly.getComponentName()).thenReturn("resultOnly");
        when(resultOnly.runOnAsyncResultDispatch()).thenReturn(true);
        WebFilter servletAsyncOnly = mock(WebFilter.class);
        when(servletAsyncOnly.getComponentName()).thenReturn("servletAsyncOnly");
        when(servletAsyncOnly.runOnServletAsyncDispatch()).thenReturn(true);
        doAnswer(inv -> {
            FilterChain chain = inv.getArgument(2);
            chain.doFilter(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(resultOnly).doFilter(any(), any(), any());
        doAnswer(inv -> {
            FilterChain chain = inv.getArgument(2);
            chain.doFilter(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(servletAsyncOnly).doFilter(any(), any(), any());
        registry.registerWebComponent(new WebFilterRegistration(resultOnly));
        registry.registerWebComponent(new WebFilterRegistration(servletAsyncOnly));
        WebContext webContext = createWebContext();
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getPath()).thenReturn("/test");
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);
        MappingResult.set(request, MappingResult.notFound());

        registry.doAsyncFilter(request, response);

        verify(resultOnly).doFilter(eq(request), eq(response), any(AsyncFilterChain.class));
        verify(servletAsyncOnly, never()).doFilter(any(), any(), any());
        verify(dh).asyncDispatchBody(request, response);
        verify(dh, never()).handleAfterFilter(any(), any(), any());

        clearInvocations(resultOnly, servletAsyncOnly, dh);

        registry.doFilter(request, response, DispatcherType.ASYNC);

        verify(servletAsyncOnly).doFilter(eq(request), eq(response), any(LocalFilterChain.class));
        verify(resultOnly, never()).doFilter(any(), any(), any());
        verify(dh).handleAfterFilter(eq(request), eq(response), any(MappingResult.class));
    }

    /** 构造一个含 REQUEST-only、无路径规则 async、/api/* async 三个 filter 的已初始化 registry。 */
    private WebFilterRegistry registryWithAsyncFilters(DispatcherHandler dh, WebFilter requestOnly,
            WebFilter asyncAlways, WebFilter asyncPathMapped) throws Exception {
        WebFilterRegistry registry = new WebFilterRegistry(dh);
        registry.registerWebComponent(new WebFilterRegistration(requestOnly));
        registry.registerWebComponent(new WebFilterRegistration(asyncAlways));
        WebFilterRegistration mapped = new WebFilterRegistration(asyncPathMapped);
        mapped.addPathPatterns("/api/*");
        registry.registerWebComponent(mapped);

        WebContext webContext = createWebContext();
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();
        return registry;
    }

    private WebFilter asyncFilter(String name) throws Exception {
        WebFilter filter = mock(WebFilter.class);
        when(filter.getComponentName()).thenReturn(name);
        when(filter.runOnAsyncResultDispatch()).thenReturn(true);
        doAnswer(invocation -> {
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(filter).doFilter(any(), any(), any());
        return filter;
    }

    /** 让 mock 的 PathMappingContext 真正存储缓存值，以便验证「只计算一次」。 */
    private PathMappingContext cachingContext(String pathRule) {
        PathMappingContext ctx = mock(PathMappingContext.class);
        when(ctx.getPathRule()).thenReturn(pathRule);
        AtomicReference<AsyncFilterChain> holder = new AtomicReference<>();
        doAnswer(inv -> {
            holder.set(inv.getArgument(0));
            return null;
        }).when(ctx).setCachedAsyncFilterChain(any());
        when(ctx.getCachedAsyncFilterChain()).thenAnswer(inv -> holder.get());
        return ctx;
    }

    @Test
    void resolveAsyncFilterChain_matchedRoute_cachesChain() throws Exception {
        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        when(requestOnly.runOnRequestDispatch()).thenReturn(true);
        WebFilterRegistry registry = registryWithAsyncFilters(mock(DispatcherHandler.class), requestOnly,
                asyncFilter("asyncAlways"), asyncFilter("asyncMapped"));
        PathMappingContext ctx = cachingContext("/api/users");
        BaseWebServerHttpRequest request = createMockRequest();
        MappingResult.set(request, MappingResult.matched(ctx));

        AsyncFilterChain first = registry.resolveAsyncFilterChain(request);
        AsyncFilterChain second = registry.resolveAsyncFilterChain(request);

        assertSame(first, second, "同一路由的异步链必须复用缓存对象，不能每次重新匹配");
        verify(ctx, times(1)).setCachedAsyncFilterChain(any());
    }

    @Test
    void doAsyncFilter_cachedChain_stateIsRequestLocal() throws Exception {
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        WebFilterRegistry registry = registryWithAsyncFilters(dh, requestOnly, asyncFilter("asyncAlways"),
                asyncFilter("asyncMapped"));
        PathMappingContext ctx = cachingContext("/api/users");
        BaseWebServerHttpRequest request1 = createMockRequest();
        BaseWebServerHttpRequest request2 = createMockRequest();
        MappingResult.set(request1, MappingResult.matched(ctx));
        MappingResult.set(request2, MappingResult.matched(ctx));
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);

        registry.doAsyncFilter(request1, response);
        registry.doAsyncFilter(request2, response);
        registry.doAsyncFilter(request1, response);

        // 末端固定回调 handler：每次派发都必须走到，证明请求上的独立 index 每次被复位
        verify(dh, times(3)).asyncDispatchBody(any(), any());
        assertSame(registry.resolveAsyncFilterChain(request1), registry.resolveAsyncFilterChain(request2),
                "两个请求必须命中同一条缓存链");
    }

    @Test
    void doAsyncFilter_filterShortCircuits_terminalNotInvoked() throws Exception {
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        // 短路 filter：不调用 chain.doFilter，链应在它这里终止
        WebFilter blocking = mock(WebFilter.class);
        when(blocking.getComponentName()).thenReturn("blocking");
        when(blocking.runOnAsyncResultDispatch()).thenReturn(true);
        WebFilterRegistry registry = registryWithAsyncFilters(dh, requestOnly, blocking, asyncFilter("neverReached"));
        BaseWebServerHttpRequest request = createMockRequest();
        MappingResult.set(request, MappingResult.notFound());
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);

        registry.doAsyncFilter(request, response);

        verify(blocking).doFilter(eq(request), eq(response), any(AsyncFilterChain.class));
        // 短路后固定末端不执行：filter 可自行写响应并终止链
        verify(dh, never()).asyncDispatchBody(any(), any());
    }

    @Test
    void doAsyncFilter_withoutBoundAsyncWebRequest_throwsIllegalState() throws Exception {
        WebFilterRegistry registry = new WebFilterRegistry(mock(DispatcherHandler.class));
        // 未绑定 PerfAsyncWebRequest：异步链缺少游标宿主，应显式报错而非静默跳过
        BaseWebServerHttpRequest request = mock(BaseWebServerHttpRequest.class);
        when(request.getRequestContext()).thenReturn(request);
        when(request.getAttribute(any(RequestAttribute.class))).thenReturn(null);
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);

        assertThrows(IllegalStateException.class, () -> registry.doAsyncFilter(request, response));
    }

    @Test
    void initCachedAsyncFilters_threeTierPathRules() throws Exception {
        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        WebFilter asyncAlways = asyncFilter("asyncAlways");
        WebFilter asyncMapped = asyncFilter("asyncMapped");
        WebFilterRegistry registry = registryWithAsyncFilters(mock(DispatcherHandler.class), requestOnly, asyncAlways,
                asyncMapped);

        PathMappingContext runtimeCtx = mock(PathMappingContext.class);
        when(runtimeCtx.getPathRule()).thenReturn("/{var}");
        List<WebFilter> runtime = registry.initCachedAsyncFilters(runtimeCtx);
        assertEquals(2, runtime.size());
        assertSame(asyncAlways, runtime.get(0), "ALWAYS 直接加入原 filter");
        assertTrue(runtime.get(1) instanceof RuntimeMappingWebFilter, "RUNTIME 包装为按实际路径匹配的 filter");

        PathMappingContext neverCtx = mock(PathMappingContext.class);
        when(neverCtx.getPathRule()).thenReturn("/other");
        List<WebFilter> never = registry.initCachedAsyncFilters(neverCtx);
        assertEquals(1, never.size(), "NEVER 应跳过路径不匹配的 filter");
        assertSame(asyncAlways, never.get(0));
    }

    @Test
    void doAsyncFilter_matchedRoute_runtimeFilterCheckedAgainstActualPath() throws Exception {
        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        WebFilter notAsync = mock(WebFilter.class);
        when(notAsync.getComponentName()).thenReturn("notAsync");
        WebFilter asyncMapped = asyncFilter("asyncMapped");
        DispatcherHandler dh = mock(DispatcherHandler.class);
        WebFilterRegistry registry = registryWithAsyncFilters(dh, requestOnly, notAsync, asyncMapped);

        PathMappingContext ctx = cachingContext("/{var}");
        BaseWebServerHttpRequest request = createMockRequest();
        when(request.getPath()).thenReturn("/other");
        MappingResult.set(request, MappingResult.matched(ctx));
        WebServerHttpResponse response = mock(WebServerHttpResponse.class);

        registry.doAsyncFilter(request, response);

        verify(asyncMapped, never()).doFilter(any(), any(), any());
        verify(dh).asyncDispatchBody(request, response);
    }

    @Test
    void resolveAsyncFilterChain_unmatched_returnsSamePrecomputedChain() throws Exception {
        WebFilter requestOnly = mock(WebFilter.class);
        when(requestOnly.getComponentName()).thenReturn("requestOnly");
        WebFilterRegistry registry = registryWithAsyncFilters(mock(DispatcherHandler.class), requestOnly,
                asyncFilter("asyncAlways"), asyncFilter("asyncMapped"));
        BaseWebServerHttpRequest request = createMockRequest();
        MappingResult.set(request, MappingResult.notFound());

        AsyncFilterChain first = registry.resolveAsyncFilterChain(request);
        AsyncFilterChain second = registry.resolveAsyncFilterChain(request);

        assertSame(first, second, "无匹配路由时也必须复用启动期预计算的链对象");
    }

    @Test
    void initPhase3_registrationsSortedByOrder() throws Exception {
        WebContext webContext = createWebContext();
        WebFilterRegistry registry = new WebFilterRegistry(mock(DispatcherHandler.class));

        WebFilter lowPriority = mock(WebFilter.class);
        when(lowPriority.getComponentName()).thenReturn("low");
        WebFilter highPriority = mock(WebFilter.class);
        when(highPriority.getComponentName()).thenReturn("high");

        registry.registerWebComponent(new WebFilterRegistration(lowPriority).order(100));
        registry.registerWebComponent(new WebFilterRegistration(highPriority).order(10));

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        assertEquals(2, registry.registrations.size());
        assertSame(highPriority, registry.registrations.get(0).getFilter());
        assertSame(lowPriority, registry.registrations.get(1).getFilter());
    }
}
