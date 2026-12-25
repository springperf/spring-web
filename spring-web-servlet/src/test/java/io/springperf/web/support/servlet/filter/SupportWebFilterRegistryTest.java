package io.springperf.web.support.servlet.filter;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.filter.RuntimeMappingWebFilter;
import io.springperf.web.core.filter.WebFilterRegistration;
import io.springperf.web.core.filter.WebFilterRegistry;
import io.springperf.web.support.servlet.context.DynamicFilterRegistration;
import io.springperf.web.support.servlet.context.PerfServletContext;
import javax.servlet.FilterRegistration;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SupportWebFilterRegistryTest {

    @Test
    void constructor_registersServletFilterAutoRegistration() throws Exception {
        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));

        java.lang.reflect.Field field = io.springperf.web.context.WebComponentContainer.class
                .getDeclaredField("autoRegisterComponentMap");
        field.setAccessible(true);
        java.util.Map<?, ?> factories = (java.util.Map<?, ?>) field.get(registry);

        assertTrue(factories.containsKey(javax.servlet.Filter.class),
                "构造器必须注册 Filter → WebFilterRegistration 的自动包装工厂");
    }

    @Test
    void constructor_extendsWebFilterRegistry() {
        assertInstanceOf(WebFilterRegistry.class, new SupportWebFilterRegistry(mock(DispatcherHandler.class)));
    }

    @Test
    void initWithWebContext_scansServletFilterBeansAndWrapsThem() throws Exception {
        // 核心逻辑：autoRegisterWebComponent(javax.servlet.Filter.class) 在 initWithWebContext 时
        // 扫描 Spring 容器中的 javax.servlet.Filter Bean，并包装为 FilterWrapper 后注册为 WebFilterRegistration
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        // 注意 stub 顺序：any(Class) 兜底在前，精确类 stub 在后（Mockito 取最后匹配的 stub）
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        javax.servlet.Filter servletFilter = mock(javax.servlet.Filter.class);
        Map<String, javax.servlet.Filter> filterMap = new HashMap<>();
        filterMap.put("servletFilter", servletFilter);
        when(ctx.getBeansOfType(javax.servlet.Filter.class)).thenReturn(filterMap);
        // FilterWrapper.initWithWebContext 需要 PerfServletContext 构建 FilterConfig
        when(webContext.getWebComponent(any(Class.class))).thenReturn(mock(PerfServletContext.class));

        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
        registry.initWithWebContext(webContext);

        // 容器中应存在包装了 servlet Filter 的 WebFilterRegistration，其内部 filter 为 FilterWrapper
        List<WebFilterRegistration> registrations = registry.getWebComponents(WebFilterRegistration.class);
        assertEquals(1, registrations.size(), "应恰好注册一个 WebFilter");
        FilterWrapper wrapper = assertInstanceOf(FilterWrapper.class, getFilterField(registrations.get(0)),
                "注册的 filter 应为 FilterWrapper");
        assertSame(servletFilter, org.springframework.test.util.ReflectionTestUtils.getField(wrapper, "filter"),
                "FilterWrapper 必须包装扫描到的那个 servlet Filter Bean");
    }

    private static Object getFilterField(WebFilterRegistration registration) throws Exception {
        java.lang.reflect.Field field = WebFilterRegistration.class.getDeclaredField("filter");
        field.setAccessible(true);
        return field.get(registration);
    }

    @Test
    void initWithWebContext_respectsWebFilterUrlPatterns() throws Exception {
        // 复现修复前 @WebFilter(urlPatterns=...) 被完全忽略、Filter 全局生效的问题
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        Map<String, javax.servlet.Filter> filterMap = new HashMap<>();
        filterMap.put("adminFilter", new AdminOnlyFilter());
        when(ctx.getBeansOfType(javax.servlet.Filter.class)).thenReturn(filterMap);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(mock(PerfServletContext.class));

        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
        registry.initWithWebContext(webContext);

        List<WebFilterRegistration> registrations = registry.getWebComponents(WebFilterRegistration.class);
        assertEquals(1, registrations.size(), "应恰好注册一个 WebFilter");
        assertEquals(java.util.Collections.singletonList("/admin/*"), readPatterns(registrations.get(0)),
                "@WebFilter urlPatterns 必须原样映射，不得混入全局 pattern");
    }

    @Test
    void initWithWebContext_filterWithoutUrlPatterns_isGlobal() throws Exception {
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        Map<String, javax.servlet.Filter> filterMap = new HashMap<>();
        filterMap.put("globalFilter", mock(javax.servlet.Filter.class));
        when(ctx.getBeansOfType(javax.servlet.Filter.class)).thenReturn(filterMap);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(mock(PerfServletContext.class));

        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
        registry.initWithWebContext(webContext);

        List<WebFilterRegistration> registrations = registry.getWebComponents(WebFilterRegistration.class);
        assertEquals(1, registrations.size());
        assertTrue(readPatterns(registrations.get(0)).isEmpty(), "无 urlPatterns 的 Filter 应全局生效（include 路径为空）");
    }

    @Test
    void initWithWebContext_appliesAnnotatedDispatcherTypes() throws Exception {
        // 编程式注册支持 FORWARD 后，注解里的 dispatcherTypes 不能继续被静默忽略：
        // 否则 @WebFilter(dispatcherTypes=FORWARD) 会「注册成功、永不执行、无告警」
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        Map<String, javax.servlet.Filter> filterMap = new HashMap<>();
        filterMap.put("forwardFilter", new ForwardScopedFilter());
        when(ctx.getBeansOfType(javax.servlet.Filter.class)).thenReturn(filterMap);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(mock(PerfServletContext.class));

        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
        registry.initWithWebContext(webContext);

        List<WebFilterRegistration> registrations = registry.getWebComponents(WebFilterRegistration.class);
        assertEquals(1, registrations.size());
        FilterWrapper wrapper = assertInstanceOf(FilterWrapper.class, getFilterField(registrations.get(0)));
        assertTrue(wrapper.runOnForwardDispatch(), "注解声明的 FORWARD 必须落到 filter 的开关上");
        assertTrue(wrapper.runOnRequestDispatch(), "注解里显式声明的 REQUEST 同样要保留");
    }

    @Test
    void initWithWebContext_errorDispatcherTypeInAnnotation_isDroppedNotFatal() throws Exception {
        // 框架没有 ERROR 派发：编程式注册会抛异常，注解型配置则跳过该类型并告警，
        // 不能让一个无法生效的常量把整个应用卡在启动期
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        Map<String, javax.servlet.Filter> filterMap = new HashMap<>();
        filterMap.put("errorFilter", new ErrorScopedFilter());
        when(ctx.getBeansOfType(javax.servlet.Filter.class)).thenReturn(filterMap);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(mock(PerfServletContext.class));

        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
        registry.initWithWebContext(webContext);

        List<WebFilterRegistration> registrations = registry.getWebComponents(WebFilterRegistration.class);
        assertEquals(1, registrations.size(), "ERROR 不应导致注册失败");
        FilterWrapper wrapper = assertInstanceOf(FilterWrapper.class, getFilterField(registrations.get(0)));
        assertTrue(wrapper.runOnRequestDispatch(), "ERROR 被丢弃后应保留声明里的 REQUEST");
        assertFalse(wrapper.runOnForwardDispatch());
        assertFalse(wrapper.runOnIncludeDispatch());
    }

    @Test
    void initWithWebContext_errorOnlyDispatcherTypeInAnnotation_disablesFilter() throws Exception {
        // 只声明 ERROR 时不能退回 REQUEST 默认：框架没有 ERROR 派发，正确语义是任何派发都不执行
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        Map<String, javax.servlet.Filter> filterMap = new HashMap<>();
        filterMap.put("errorOnlyFilter", new ErrorOnlyScopedFilter());
        when(ctx.getBeansOfType(javax.servlet.Filter.class)).thenReturn(filterMap);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(mock(PerfServletContext.class));

        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
        registry.initWithWebContext(webContext);

        List<WebFilterRegistration> registrations = registry.getWebComponents(WebFilterRegistration.class);
        assertEquals(1, registrations.size());
        FilterWrapper wrapper = assertInstanceOf(FilterWrapper.class, getFilterField(registrations.get(0)));
        assertFalse(wrapper.runOnRequestDispatch(), "只声明 ERROR 的 filter 不得在 REQUEST 执行");
        assertFalse(wrapper.runOnForwardDispatch());
        assertFalse(wrapper.runOnIncludeDispatch());
        assertFalse(wrapper.runOnAsyncResultDispatch(), "只声明 ERROR 的 filter 同样不得进入异步结果链");
        assertFalse(wrapper.runOnServletAsyncDispatch());
    }

    @Test
    void dynamicFilter_asyncResultViewUsesUnionOfAllMappings() throws Exception {
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());

        DynamicFilterRegistration dynamic = mock(DynamicFilterRegistration.class);
        when(dynamic.getName()).thenReturn("multiDispatchFilter");
        when(dynamic.getFilter()).thenReturn(mock(javax.servlet.Filter.class));
        when(dynamic.getInitParameters()).thenReturn(Collections.emptyMap());
        Map<javax.servlet.DispatcherType, Map<Boolean, Set<String>>> patterns = new EnumMap<>(
                javax.servlet.DispatcherType.class);
        patterns.put(javax.servlet.DispatcherType.REQUEST,
                Collections.singletonMap(true, Collections.singleton("/req/*")));
        patterns.put(javax.servlet.DispatcherType.ASYNC,
                Collections.singletonMap(true, Collections.singleton("/async/*")));
        when(dynamic.getUrlPatternsByTypeAndMatch()).thenReturn(patterns);
        when(dynamic.getServletNamesByTypeAndMatch()).thenReturn(Collections.emptyMap());

        PerfServletContext servletCtx = mock(PerfServletContext.class);
        when(servletCtx.claimFilterRegistrations()).thenReturn(Collections.singletonList(dynamic));
        when(webContext.getWebComponent(any(Class.class))).thenReturn(servletCtx);

        SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        registry.initComponentPhase2();
        registry.initComponentPhase3();

        @SuppressWarnings("unchecked")
        List<WebFilterRegistration> registrations = (List<WebFilterRegistration>) org.springframework.test.util.ReflectionTestUtils
                .getField(registry, "registrations");
        assertNotNull(registrations);
        assertEquals(3, registrations.size(), "REQUEST 视图 + ASYNC 视图 + 异步结果链专用视图");

        WebFilterRegistration asyncResultRegistration = null;
        FilterWrapper asyncResultView = null;
        for (WebFilterRegistration registration : registrations) {
            FilterWrapper wrapper = assertInstanceOf(FilterWrapper.class, getFilterField(registration));
            if (wrapper.runOnAsyncResultDispatch()) {
                asyncResultRegistration = registration;
                asyncResultView = wrapper;
            }
        }
        assertNotNull(asyncResultView);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("/req/*", "/async/*")),
                new java.util.HashSet<>(readPatterns(asyncResultRegistration)));
        assertFalse(asyncResultView.runOnRequestDispatch());
        assertFalse(asyncResultView.runOnServletAsyncDispatch(), "异步结果链视图不得重复参与 Servlet ASYNC 派发");

        FilterWrapper servletAsyncView = registrations.stream().map(registration -> {
            try {
                return assertInstanceOf(FilterWrapper.class, getFilterField(registration));
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        }).filter(FilterWrapper::runOnServletAsyncDispatch).findFirst()
                .orElseThrow(() -> new AssertionError("expected an ASYNC dispatch view"));
        assertTrue(servletAsyncView.runOnServletAsyncDispatch());
        assertFalse(servletAsyncView.runOnAsyncResultDispatch(), "派发类型视图不得再参与异步结果链");
    }

    @Test
    void toCoreType_coversEveryJavaxConstant() {
        // 两套枚举靠常量名映射（core 不依赖 javax.servlet-api）：任一常量改名都会在这里立刻暴露
        for (javax.servlet.DispatcherType type : javax.servlet.DispatcherType.values()) {
            assertEquals(type.name(), SupportWebFilterRegistry.toCoreType(type).name());
        }
    }

    @javax.servlet.annotation.WebFilter(urlPatterns = "/*", dispatcherTypes = {
            javax.servlet.DispatcherType.REQUEST, javax.servlet.DispatcherType.FORWARD })
    static class ForwardScopedFilter implements javax.servlet.Filter {
        @Override
        public void doFilter(javax.servlet.ServletRequest request, javax.servlet.ServletResponse response,
                javax.servlet.FilterChain chain) {
        }

        @Override
        public void init(javax.servlet.FilterConfig filterConfig) {
        }

        @Override
        public void destroy() {
        }
    }

    @javax.servlet.annotation.WebFilter(urlPatterns = "/*", dispatcherTypes = {
            javax.servlet.DispatcherType.REQUEST, javax.servlet.DispatcherType.ERROR })
    static class ErrorScopedFilter implements javax.servlet.Filter {
        @Override
        public void doFilter(javax.servlet.ServletRequest request, javax.servlet.ServletResponse response,
                javax.servlet.FilterChain chain) {
        }

        @Override
        public void init(javax.servlet.FilterConfig filterConfig) {
        }

        @Override
        public void destroy() {
        }
    }

    @javax.servlet.annotation.WebFilter(urlPatterns = "/*", dispatcherTypes = javax.servlet.DispatcherType.ERROR)
    static class ErrorOnlyScopedFilter implements javax.servlet.Filter {
        @Override
        public void doFilter(javax.servlet.ServletRequest request, javax.servlet.ServletResponse response,
                javax.servlet.FilterChain chain) {
        }

        @Override
        public void init(javax.servlet.FilterConfig filterConfig) {
        }

        @Override
        public void destroy() {
        }
    }

    @javax.servlet.annotation.WebFilter(urlPatterns = "/admin/*")
    static class AdminOnlyFilter implements javax.servlet.Filter {
        @Override
        public void doFilter(javax.servlet.ServletRequest request, javax.servlet.ServletResponse response,
                javax.servlet.FilterChain chain) {
        }

        @Override
        public void init(javax.servlet.FilterConfig filterConfig) {
        }

        @Override
        public void destroy() {
        }
    }

    private static java.util.List<String> readPatterns(WebFilterRegistration registration) throws Exception {
        java.lang.reflect.Field field = WebFilterRegistration.class.getDeclaredField("includePatterns");
        field.setAccessible(true);
        return (java.util.List<String>) field.get(registration);
    }

    @Test
    void resolveUrlPatterns_subclassFilterReadsInheritedAnnotation() {
        // 复现 M6：被子类继承（非 @Inherited）或被 CGLIB 代理的 Filter，getClass().getAnnotation
        // 取不到注解会被静默升格为全局 Filter；findMergedAnnotation 沿超类查找可正确解析。
        String[] patterns = SupportWebFilterRegistry.resolveUrlPatterns(new AdminOnlyFilterSub());
        assertEquals(1, patterns.length, "@WebFilter 注解应沿超类被解析");
        assertEquals("/admin/*", patterns[0]);
    }

    @Test
    void resolveUrlPatterns_valueOnlyAnnotation_usesValueFallback() {
        // resolveUrlPatterns 有 urlPatterns.length == 0 → value() 的回退分支，删掉会把
        // @WebFilter("/x") 声明的过滤器静默升格为全局，正是本文件其它用例在防的安全回归。
        assertArrayEquals(new String[] { "/value-only" },
                SupportWebFilterRegistry.resolveUrlPatterns(new ValueOnlyFilter()));
    }

    static class AdminOnlyFilterSub extends AdminOnlyFilter {
    }

    @javax.servlet.annotation.WebFilter("/value-only")
    static class ValueOnlyFilter implements javax.servlet.Filter {
        @Override
        public void init(javax.servlet.FilterConfig filterConfig) {
        }

        @Override
        public void doFilter(javax.servlet.ServletRequest request, javax.servlet.ServletResponse response,
                javax.servlet.FilterChain chain) {
        }

        @Override
        public void destroy() {
        }
    }

    // ==================== 动态注册（addFilter）认领 ====================

    @Test
    void initComponentPhase3_appendsDynamicallyRegisteredFilterWithInitParams() throws Exception {
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        io.springperf.web.context.ApplicationProperties props = mock(
                io.springperf.web.context.ApplicationProperties.class);
        when(props.getPropertyNames(org.mockito.ArgumentMatchers.anyString())).thenReturn(Collections.emptyList());
        when(webContext.getProps()).thenReturn(props);
        PerfServletContext servletContext = new PerfServletContext(webContext);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(servletContext);
        try {
            TrackingFilter filter = new TrackingFilter();
            javax.servlet.FilterRegistration.Dynamic dynamic = servletContext.addFilter("dyn", filter);
            dynamic.setInitParameter("k", "v");
            dynamic.addMappingForUrlPatterns(null, true, "/dyn/*");

            SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
            registry.initWithWebContext(webContext);
            registry.initComponentPhase1();
            registry.initComponentPhase2();
            registry.initComponentPhase3();

            assertEquals(1, filter.initCalls, "动态注册的 filter 必须走 init（否则 init-param 永远不生效）");
            assertEquals("v", filter.initParam);
            assertEquals("dyn", filter.filterName, "FilterConfig#getFilterName 必须返回注册名，不能带内部前缀");
            List<?> allFilters = (List<?>) org.springframework.test.util.ReflectionTestUtils.getField(registry,
                    "allFilters");
            assertNotNull(allFilters);
            assertEquals(1, allFilters.size(), "动态注册的 filter 应进入 filter 链");
            RuntimeMappingWebFilter runtime = assertInstanceOf(RuntimeMappingWebFilter.class, allFilters.get(0),
                    "有路径规则时应包装为运行时匹配");
            assertTrue(runtime.matches("/dyn/page"), "动态注册的 filter 必须对匹配路径生效");
            assertFalse(runtime.matches("/other"), "不得静默升格为全局 filter");
            assertInstanceOf(FilterWrapper.class, runtime.getDelegate(), "链上的 delegate 应是 FilterWrapper");

            // 注册进链还不够：必须在一次匹配路径的请求中真的被调用
            io.springperf.web.http.WebServerHttpRequest httpRequest = mock(
                    io.springperf.web.http.WebServerHttpRequest.class);
            io.springperf.web.http.WebServerHttpResponse httpResponse = mock(
                    io.springperf.web.http.WebServerHttpResponse.class);
            io.springperf.web.core.filter.FilterChain filterChain = mock(
                    io.springperf.web.core.filter.FilterChain.class);
            when(httpRequest.getPath()).thenReturn("/dyn/page");
            when(httpRequest.getRequestContext()).thenReturn(mock(io.springperf.web.http.RequestContext.class));
            runtime.doFilter(httpRequest, httpResponse, filterChain);
            assertEquals(1, filter.doFilterCalls, "动态注册的 filter 必须在匹配路径的请求中被调用一次");
        } finally {
            servletContext.destroyComponent();
        }
    }

    @Test
    void initComponentPhase3_expandsServletNameMappingsToUrlPatterns() throws Exception {
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        io.springperf.web.context.ApplicationProperties props = mock(
                io.springperf.web.context.ApplicationProperties.class);
        when(props.getPropertyNames(org.mockito.ArgumentMatchers.anyString())).thenReturn(Collections.emptyList());
        when(webContext.getProps()).thenReturn(props);
        PerfServletContext servletContext = new PerfServletContext(webContext);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(servletContext);
        try {
            servletContext.addServlet("dynS", mock(javax.servlet.Servlet.class)).addMapping("/dyn/servlet/*");
            TrackingFilter filter = new TrackingFilter();
            javax.servlet.FilterRegistration.Dynamic dynamic = servletContext.addFilter("dyn", filter);
            dynamic.addMappingForServletNames(null, true, "dynS");

            SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
            registry.initWithWebContext(webContext);
            registry.initComponentPhase1();
            registry.initComponentPhase2();
            registry.initComponentPhase3();

            List<?> allFilters = (List<?>) org.springframework.test.util.ReflectionTestUtils.getField(registry,
                    "allFilters");
            assertNotNull(allFilters);
            assertEquals(1, allFilters.size(), "按 servlet 名映射的 filter 应进入 filter 链");
            RuntimeMappingWebFilter runtime = assertInstanceOf(RuntimeMappingWebFilter.class, allFilters.get(0));
            assertTrue(runtime.matches("/dyn/servlet/page"), "servlet 名映射应展开成目标 servlet 的 URL pattern");
            assertFalse(runtime.matches("/other"), "展开后仍受路径限制，不得升格为全局 filter");

            io.springperf.web.http.WebServerHttpRequest httpRequest = mock(
                    io.springperf.web.http.WebServerHttpRequest.class);
            io.springperf.web.http.WebServerHttpResponse httpResponse = mock(
                    io.springperf.web.http.WebServerHttpResponse.class);
            io.springperf.web.core.filter.FilterChain filterChain = mock(
                    io.springperf.web.core.filter.FilterChain.class);
            when(httpRequest.getPath()).thenReturn("/dyn/servlet/page");
            when(httpRequest.getRequestContext()).thenReturn(mock(io.springperf.web.http.RequestContext.class));
            runtime.doFilter(httpRequest, httpResponse, filterChain);
            assertEquals(1, filter.doFilterCalls, "按 servlet 名映射的 filter 必须在目标路径实际生效");
        } finally {
            servletContext.destroyComponent();
        }
    }

    @Test
    void initComponentPhase3_matchAfterFalsePrependsInRegistrationOrder() throws Exception {
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        io.springperf.web.context.ApplicationProperties props = mock(
                io.springperf.web.context.ApplicationProperties.class);
        when(props.getPropertyNames(org.mockito.ArgumentMatchers.anyString())).thenReturn(Collections.emptyList());
        when(webContext.getProps()).thenReturn(props);
        PerfServletContext servletContext = new PerfServletContext(webContext);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(servletContext);
        try {
            TrackingFilter before1 = new TrackingFilter();
            TrackingFilter before2 = new TrackingFilter();
            TrackingFilter after = new TrackingFilter();
            servletContext.addFilter("before1", before1).addMappingForUrlPatterns(null, false, "/dyn/*");
            servletContext.addFilter("before2", before2).addMappingForUrlPatterns(null, false, "/dyn/*");
            servletContext.addFilter("after", after).addMappingForUrlPatterns(null, true, "/dyn/*");

            SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
            registry.initWithWebContext(webContext);
            registry.initComponentPhase1();
            registry.initComponentPhase2();
            registry.initComponentPhase3();

            List<?> allFilters = (List<?>) org.springframework.test.util.ReflectionTestUtils.getField(registry,
                    "allFilters");
            assertNotNull(allFilters);
            assertEquals(3, allFilters.size());
            assertSame(before1, delegateOf(allFilters.get(0)), "链首组应保持注册顺序（before1 先注册）");
            assertSame(before2, delegateOf(allFilters.get(1)), "链首组应保持注册顺序（before2 后注册）");
            assertSame(after, delegateOf(allFilters.get(2)), "isMatchAfter=true 应追加在链尾");
        } finally {
            servletContext.destroyComponent();
        }
    }

    @Test
    void initComponentPhase3_sameFilterWithBothMatchAfterValues_mergesIntoOneChainEntry() throws Exception {
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        io.springperf.web.context.ApplicationProperties props = mock(
                io.springperf.web.context.ApplicationProperties.class);
        when(props.getPropertyNames(org.mockito.ArgumentMatchers.anyString())).thenReturn(Collections.emptyList());
        when(webContext.getProps()).thenReturn(props);
        PerfServletContext servletContext = new PerfServletContext(webContext);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(servletContext);
        try {
            TrackingFilter mixed = new TrackingFilter();
            TrackingFilter after = new TrackingFilter();
            FilterRegistration.Dynamic mixedRegistration = servletContext.addFilter("mixed", mixed);
            // 两个 pattern 重叠：若拆成两条链项，/api/x 会在一次请求里命中同一 filter 两次
            mixedRegistration.addMappingForUrlPatterns(null, false, "/api/*");
            mixedRegistration.addMappingForUrlPatterns(null, true, "/*");
            servletContext.addFilter("after", after).addMappingForUrlPatterns(null, true, "/tail/*");

            SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
            registry.initWithWebContext(webContext);
            registry.initComponentPhase1();
            registry.initComponentPhase2();
            registry.initComponentPhase3();

            List<?> allFilters = (List<?>) org.springframework.test.util.ReflectionTestUtils.getField(registry,
                    "allFilters");
            assertNotNull(allFilters);
            assertEquals(2, allFilters.size(), "同一 filter 同类型下的多次声明必须合并成一条链项，避免一次请求重复执行");
            assertSame(mixed, delegateOf(allFilters.get(0)), "混用 isMatchAfter 时合并后取链首位置");
            assertSame(after, delegateOf(allFilters.get(1)));
            RuntimeMappingWebFilter merged = (RuntimeMappingWebFilter) allFilters.get(0);
            assertTrue(merged.matches("/api/x"), "合并后应保留 isMatchAfter=false 的 pattern");
            assertTrue(merged.matches("/other/x"), "合并后应保留 isMatchAfter=true 的 pattern");
        } finally {
            servletContext.destroyComponent();
        }
    }

    private static javax.servlet.Filter delegateOf(Object registered) {
        io.springperf.web.core.filter.WebFilter webFilter = registered instanceof RuntimeMappingWebFilter
                ? ((RuntimeMappingWebFilter) registered).getDelegate()
                : (io.springperf.web.core.filter.WebFilter) registered;
        return (javax.servlet.Filter) org.springframework.test.util.ReflectionTestUtils.getField(webFilter, "filter");
    }

    @Test
    void initComponentPhase3_unknownServletNameMappingIsIgnored() throws Exception {
        WebContext webContext = mock(WebContext.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(webContext.getCtx()).thenReturn(ctx);
        when(ctx.getBeansOfType(any(Class.class))).thenReturn(Collections.emptyMap());
        io.springperf.web.context.ApplicationProperties props = mock(
                io.springperf.web.context.ApplicationProperties.class);
        when(props.getPropertyNames(org.mockito.ArgumentMatchers.anyString())).thenReturn(Collections.emptyList());
        when(webContext.getProps()).thenReturn(props);
        PerfServletContext servletContext = new PerfServletContext(webContext);
        when(webContext.getWebComponent(any(Class.class))).thenReturn(servletContext);
        try {
            TrackingFilter filter = new TrackingFilter();
            servletContext.addFilter("dyn", filter).addMappingForServletNames(null, true, "missing");

            SupportWebFilterRegistry registry = new SupportWebFilterRegistry(mock(DispatcherHandler.class));
            registry.initWithWebContext(webContext);
            registry.initComponentPhase1();
            registry.initComponentPhase2();
            registry.initComponentPhase3();

            List<?> allFilters = (List<?>) org.springframework.test.util.ReflectionTestUtils.getField(registry,
                    "allFilters");
            assertNotNull(allFilters);
            assertTrue(allFilters.isEmpty(), "引用不存在的 servlet 名不得阻断启动，也不得升格为全局 filter");
        } finally {
            servletContext.destroyComponent();
        }
    }

    /** 记录 init / doFilter 次数、init-param 与 filter name：动态注册的配置与执行都必须真的生效。 */
    static class TrackingFilter implements javax.servlet.Filter {
        int initCalls;
        int doFilterCalls;
        String initParam;
        String filterName;

        @Override
        public void init(javax.servlet.FilterConfig filterConfig) {
            initCalls++;
            initParam = filterConfig.getInitParameter("k");
            filterName = filterConfig.getFilterName();
        }

        @Override
        public void doFilter(javax.servlet.ServletRequest request, javax.servlet.ServletResponse response,
                javax.servlet.FilterChain chain) {
            doFilterCalls++;
        }

        @Override
        public void destroy() {
        }
    }
}
