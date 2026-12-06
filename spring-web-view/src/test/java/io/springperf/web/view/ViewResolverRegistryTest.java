package io.springperf.web.view;

import io.springperf.web.context.ApplicationProperties;
import io.springperf.web.context.PropertiesConstant;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.mapping.MappingRegistry;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.http.WebServerHttpRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.concurrent.ListenableFuture;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.context.request.async.WebAsyncTask;
import org.springframework.web.method.HandlerMethod;

import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ViewResolverRegistryTest {

    private WebContext webContext;
    private ViewResolverRegistry registry;
    private ApplicationProperties props;

    @BeforeEach
    void setUp() {
        props = mock(ApplicationProperties.class);
        when(props.get(PropertiesConstant.CONTEXT_PATH, "/")).thenReturn("/");
        when(props.getBoolean(PropertiesConstant.CHECK_ON_STARTUP, true)).thenReturn(true);
        webContext = new WebContext(mock(DispatcherHandler.class), props);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(ctx.getBeansOfType(any())).thenReturn(Collections.emptyMap());
        webContext.setCtx(ctx);
        registry = new ViewResolverRegistry();
    }

    @Test
    void hasViewResolvers_false_byDefault() {
        assertFalse(registry.hasViewResolvers());
    }

    @Test
    void hasViewResolvers_true_afterRegisteringResolver() {
        ViewResolver resolver = mock(ViewResolver.class);
        when(resolver.getComponentName()).thenReturn("testResolver");
        when(resolver.isEnabled()).thenReturn(true);
        registry.registerWebComponent(resolver);
        assertTrue(registry.hasViewResolvers());
    }

    @Test
    void hasViewResolvers_false_whenAllResolversDisabled() {
        ViewResolver disabled = mock(ViewResolver.class);
        when(disabled.getComponentName()).thenReturn("disabledResolver");
        when(disabled.isEnabled()).thenReturn(false);
        registry.registerWebComponent(disabled);
        assertFalse(registry.hasViewResolvers(), "禁用引擎不应让启动期校验误判为「有可用引擎」");
    }

    @Test
    void resolve_nullViewName_returnsNull() {
        assertNull(registry.resolve(null, mock(WebServerHttpRequest.class)));
    }

    @Test
    void registerMediaTypeSuffix_replacesExistingSuffixAndPreservesRegistrationOrder() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_XML, "xml");
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "jsn");
        ViewResolver resolver = enabledResolver("replacedSuffixResolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes("application/xml;q=0.9,application/json;q=0.8"));
        when(req.getHeaders()).thenReturn(headers);
        when(resolver.resolveViewName(eq("home.xml"), any(Locale.class), eq(req))).thenReturn(null);
        View jsonView = mock(View.class);
        when(resolver.resolveViewName(eq("home.jsn"), any(Locale.class), eq(req))).thenReturn(jsonView);

        View resolved = registry.resolve("home", req);

        assertNotNull(resolved);
        assertEquals("application/json", resolved.getContentType());
        InOrder order = inOrder(resolver);
        order.verify(resolver).resolveViewName(eq("home.xml"), any(Locale.class), eq(req));
        order.verify(resolver).resolveViewName(eq("home.jsn"), any(Locale.class), eq(req));
        verify(resolver, never()).resolveViewName(eq("home.json"), any(), any());
    }

    @Test
    void resolve_noResolvers_returnsNull() {
        assertNull(registry.resolve("home", mock(WebServerHttpRequest.class)));
    }

    private WebServerHttpRequest mockReq() {
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        when(req.getLocale()).thenReturn(Locale.US);
        return req;
    }

    @Test
    void resolve_acceptHeader_prefersNegotiatedViewNameAndContentType() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        ViewResolver resolver = mock(ViewResolver.class);
        when(resolver.getComponentName()).thenReturn("negotiatedResolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        when(req.getHeaders()).thenReturn(headers);
        View jsonView = mock(View.class);
        when(resolver.resolveViewName(eq("home.json"), any(Locale.class), eq(req))).thenReturn(jsonView);

        View resolved = registry.resolve("home", req);
        assertNotNull(resolved);
        assertEquals("application/json", resolved.getContentType(), "协商命中的视图应覆盖默认 Content-Type");
        verify(resolver).resolveViewName(eq("home.json"), any(Locale.class), eq(req));
    }

    @Test
    void resolve_multipleSuffixes_triesLowerQualityCandidateAfterHigherOneMisses() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_XML, "xml");
        ViewResolver resolver = enabledResolver("multiResolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes("application/json;q=0.4,application/xml;q=0.9"));
        when(req.getHeaders()).thenReturn(headers);
        // xml 质量值更高先试且未命中，随后应回退到 json 候选
        when(resolver.resolveViewName(eq("home.xml"), any(Locale.class), eq(req))).thenReturn(null);
        View jsonView = mock(View.class);
        when(resolver.resolveViewName(eq("home.json"), any(Locale.class), eq(req))).thenReturn(jsonView);

        // 协商命中会被 NegotiatedView 包裹（覆盖 Content-Type），因此按 Content-Type 断言而非实例
        View resolved = registry.resolve("home", req);
        assertNotNull(resolved);
        assertEquals("application/json", resolved.getContentType());
        InOrder order = inOrder(resolver);
        order.verify(resolver).resolveViewName(eq("home.xml"), any(Locale.class), eq(req));
        order.verify(resolver).resolveViewName(eq("home.json"), any(Locale.class), eq(req));
    }

    @Test
    void resolve_bestAcceptMatch_alignsWithSpringSpecificitySort() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_XML, "xml");
        ViewResolver resolver = enabledResolver("specificityResolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        // json 有两个变体：带 charset 的 q=0.3 与不带 charset 的 q=0.9。
        // Spring 的 MediaType.sortBySpecificityAndQuality 会把后者排前面，bestAccept 必须同口径，
        // 于是 json 候选(0.9) 排在 xml 候选(0.6) 前面。
        headers.setAccept(MediaType
                .parseMediaTypes("application/json;charset=UTF-8;q=0.3,application/json;q=0.9,application/xml;q=0.6"));
        when(req.getHeaders()).thenReturn(headers);

        when(resolver.resolveViewName(eq("home.json"), any(Locale.class), eq(req))).thenReturn(null);
        View xmlView = mock(View.class);
        when(resolver.resolveViewName(eq("home.xml"), any(Locale.class), eq(req))).thenReturn(xmlView);

        View resolved = registry.resolve("home", req);
        assertNotNull(resolved);
        assertEquals("application/xml", resolved.getContentType());
        InOrder order = inOrder(resolver);
        order.verify(resolver).resolveViewName(eq("home.json"), any(Locale.class), eq(req));
        order.verify(resolver).resolveViewName(eq("home.xml"), any(Locale.class), eq(req));
    }

    @Test
    void resolve_browserAcceptWithWildcard_doesNotSelectJsonView() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        ViewResolver resolver = enabledResolver("browserResolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType
                .parseMediaTypes("text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,*/*;q=0.8"));
        when(req.getHeaders()).thenReturn(headers);
        View htmlView = mock(View.class);
        when(resolver.resolveViewName(eq("home"), any(Locale.class), eq(req))).thenReturn(htmlView);
        when(resolver.resolveViewName(eq("home.json"), any(Locale.class), eq(req))).thenReturn(mock(View.class));

        assertSame(htmlView, registry.resolve("home", req), "浏览器 Accept 中的 */* 不得把普通页面协商成 home.json");
        verify(resolver, never()).resolveViewName(eq("home.json"), any(), any());
    }

    @Test
    void resolve_acceptWithZeroQuality_doesNotSelectJsonView() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        ViewResolver resolver = enabledResolver("q0Resolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes("application/json;q=0,text/html"));
        when(req.getHeaders()).thenReturn(headers);
        View htmlView = mock(View.class);
        when(resolver.resolveViewName(eq("home"), any(Locale.class), eq(req))).thenReturn(htmlView);
        when(resolver.resolveViewName(eq("home.json"), any(Locale.class), eq(req))).thenReturn(mock(View.class));

        assertSame(htmlView, registry.resolve("home", req), "q=0 表示客户端明确拒绝该表示");
        verify(resolver, never()).resolveViewName(eq("home.json"), any(), any());
    }

    @Test
    void resolve_equalPriorityCandidates_preserveSuffixRegistrationOrder() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        registry.registerMediaTypeSuffix(MediaType.parseMediaType("application/*"), "alt");
        ViewResolver resolver = enabledResolver("tieResolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes("application/json"));
        when(req.getHeaders()).thenReturn(headers);
        when(resolver.resolveViewName(eq("home.json"), any(Locale.class), eq(req))).thenReturn(null);
        View altView = mock(View.class);
        when(resolver.resolveViewName(eq("home.alt"), any(Locale.class), eq(req))).thenReturn(altView);

        View resolved = registry.resolve("home", req);

        assertNotNull(resolved);
        assertEquals("application/*", resolved.getContentType());
        InOrder order = inOrder(resolver);
        order.verify(resolver).resolveViewName(eq("home.json"), any(Locale.class), eq(req));
        order.verify(resolver).resolveViewName(eq("home.alt"), any(Locale.class), eq(req));
    }

    @Test
    void resolve_explicitHtmlQ0_doesNotFallBackToRawView() throws Exception {
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        ViewResolver resolver = enabledResolver("q0RawResolver");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes("text/html;q=0,application/json;q=0.5"));
        when(req.getHeaders()).thenReturn(headers);
        when(resolver.resolveViewName(eq("home"), any(Locale.class), eq(req))).thenReturn(mock(View.class));

        assertNull(registry.resolve("home", req), "text/html;q=0 时不得用原始 HTML 视图兜底");
        verify(resolver, never()).resolveViewName(eq("home"), any(), any());
    }

    /** mock 的布尔默认值是 false，启动期相关用例必须显式桩 isEnabled，否则整段检测逻辑不会被执行。 */
    private static ViewResolver enabledResolver(String name) {
        ViewResolver resolver = mock(ViewResolver.class);
        when(resolver.getComponentName()).thenReturn(name);
        when(resolver.isEnabled()).thenReturn(true);
        return resolver;
    }

    @Test
    void resolve_firstMatchingResolverWins() throws Exception {
        ViewResolver r1 = mock(ViewResolver.class);
        when(r1.getComponentName()).thenReturn("r1");
        when(r1.getOrder()).thenReturn(10);
        ViewResolver r2 = mock(ViewResolver.class);
        when(r2.getComponentName()).thenReturn("r2");
        when(r2.getOrder()).thenReturn(20);
        registry.registerWebComponent(r1);
        registry.registerWebComponent(r2);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        View view = mock(View.class);
        when(r1.resolveViewName(eq("home"), any(Locale.class), eq(req))).thenReturn(view);

        assertSame(view, registry.resolve("home", req));
        verify(r2, never()).resolveViewName(any(), any(), any());
    }

    @Test
    void resolve_skipsToNextResolver_whenFirstReturnsNull() throws Exception {
        ViewResolver r1 = mock(ViewResolver.class);
        when(r1.getComponentName()).thenReturn("r1");
        when(r1.getOrder()).thenReturn(10);
        ViewResolver r2 = mock(ViewResolver.class);
        when(r2.getComponentName()).thenReturn("r2");
        when(r2.getOrder()).thenReturn(20);
        registry.registerWebComponent(r1);
        registry.registerWebComponent(r2);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        View view = mock(View.class);
        when(r1.resolveViewName(any(), any(), any())).thenReturn(null);
        when(r2.resolveViewName(eq("home"), any(), eq(req))).thenReturn(view);

        assertSame(view, registry.resolve("home", req));
        verify(r1).resolveViewName(eq("home"), eq(Locale.US), eq(req));
    }

    @Test
    void resolve_resolverThrows_propagatesWithCause() throws Exception {
        ViewResolver r1 = mock(ViewResolver.class);
        when(r1.getComponentName()).thenReturn("r1");
        when(r1.getOrder()).thenReturn(10);
        ViewResolver r2 = mock(ViewResolver.class);
        when(r2.getComponentName()).thenReturn("r2");
        when(r2.getOrder()).thenReturn(20);
        registry.registerWebComponent(r1);
        registry.registerWebComponent(r2);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        RuntimeException cause = new RuntimeException("template syntax error");
        when(r1.resolveViewName(any(), any(), any())).thenThrow(cause);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> registry.resolve("home", req));
        assertSame(cause, ex.getCause(), "模板语法错误等根因必须保留");
        assertTrue(ex.getMessage().contains("home"));
        verify(r2, never()).resolveViewName(any(), any(), any());
    }

    @Test
    void resolve_withoutNegotiationConfig_doesNotReadAcceptHeader() throws Exception {
        ViewResolver resolver = enabledResolver("noNegotiation");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        when(req.getLocale()).thenReturn(Locale.US);

        View view = mock(View.class);
        when(resolver.resolveViewName("home", Locale.US, req)).thenReturn(view);

        assertSame(view, registry.resolve("home", req));
        // 未配置媒体类型后缀时直接走无协商快路径：不读取请求头、不构建协商候选
        verify(req, never()).getHeaders();
    }

    @Test
    void resolve_withoutNegotiationConfig_htmlQ0_stillResolvesRawView() throws Exception {
        ViewResolver resolver = enabledResolver("noNegotiationQ0");
        registry.registerWebComponent(resolver);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        WebServerHttpRequest req = mockReq();
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes("text/html;q=0"));
        when(req.getHeaders()).thenReturn(headers);

        View htmlView = mock(View.class);
        when(resolver.resolveViewName(eq("home"), any(Locale.class), eq(req))).thenReturn(htmlView);

        assertSame(htmlView, registry.resolve("home", req), "未配置协商时不应因 text/html;q=0 让原本可解析的视图变成 500");
    }

    @Test
    void resolve_nullRequest_usesDefaultLocale() throws Exception {
        ViewResolver r1 = mock(ViewResolver.class);
        when(r1.getComponentName()).thenReturn("r1");
        registry.registerWebComponent(r1);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();

        when(r1.resolveViewName(eq("home"), eq(Locale.getDefault()), isNull())).thenReturn(mock(View.class));
        assertNotNull(registry.resolve("home", null));
    }

    @Test
    void hasResponseBody_methodAnnotation_detects() throws Exception {
        class Controller {
            @ResponseBody
            public String json() {
                return "x";
            }
        }
        assertTrue(ViewResolverRegistry.hasResponseBody(Controller.class.getMethod("json"), Controller.class));
    }

    @Test
    void hasResponseBody_classAnnotation_detects() throws Exception {
        @ResponseBody
        class Controller {
            public String json() {
                return "x";
            }
        }
        assertTrue(ViewResolverRegistry.hasResponseBody(Controller.class.getMethod("json"), Controller.class));
    }

    @Test
    void hasResponseBody_noAnnotation_returnsFalse() throws Exception {
        class Controller {
            public String view() {
                return "x";
            }
        }
        assertFalse(ViewResolverRegistry.hasResponseBody(Controller.class.getMethod("view"), Controller.class));
    }

    @Test
    void initComponentPhase3_withoutResolvers_returnsEarly() throws Exception {
        MappingRegistry mappings = spy(new MappingRegistry());
        webContext.registerWebComponent(mappings);
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        assertDoesNotThrow(registry::initComponentPhase3);
        // 容器里即便有 MappingRegistry，没有启用引擎时也不得进入遍历
        verify(mappings, never()).getMappingContextList();
    }

    @Test
    void initComponentPhase3_noMappingRegistry_returnsEarly() throws Exception {
        registry.registerWebComponent(enabledResolver("r1"));
        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        assertDoesNotThrow(registry::initComponentPhase3);
        // 必须真的越过 hasViewResolvers 守卫，否则「无 MappingRegistry」这条分支从未被执行
        verify(props, atLeastOnce()).getBoolean(PropertiesConstant.CHECK_ON_STARTUP, true);
    }

    @Test
    void initComponentPhase3_withMappingRegistry_iteratesViewMethods() throws Exception {
        registry.registerWebComponent(enabledResolver("r1"));

        MappingRegistry mappingRegistry = spy(new MappingRegistry());
        webContext.registerWebComponent(mappingRegistry);

        class Controller {
            public String home() {
                return "home";
            }

            @ResponseBody
            public String api() {
                return "api";
            }
        }
        HandlerMethod hm = new HandlerMethod(new Controller(), Controller.class.getMethod("home"));
        PathMappingContext viewMapping = new PathMappingContext(hm, Collections.emptyList(), "/home");
        mappingRegistry.registerMapping(viewMapping);
        HandlerMethod hm2 = new HandlerMethod(new Controller(), Controller.class.getMethod("api"));
        PathMappingContext jsonMapping = new PathMappingContext(hm2, Collections.emptyList(), "/api");
        mappingRegistry.registerMapping(jsonMapping);

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        assertDoesNotThrow(registry::initComponentPhase3);
        // 检测逻辑唯一的可观测产物是 INFO 日志（本模块 SLF4J 为 NOP），故这里锁定「确实进入遍历」；
        // @ResponseBody 筛选正确性由 hasResponseBody_* 与 ViewReturnValueResolverTest 的 VIEW_NAME_KEY 用例守住。
        verify(mappingRegistry, times(1)).getMappingContextList();
    }

    @Test
    void initComponentPhase3_noViewMethods_shortCircuitsDetection() throws Exception {
        registry.registerWebComponent(enabledResolver("r1"));
        MappingRegistry mappingRegistry = spy(new MappingRegistry());
        webContext.registerWebComponent(mappingRegistry);

        class Controller {
            @ResponseBody
            public String api() {
                return "api";
            }

            public int count() {
                return 1;
            }
        }
        PathMappingContext json = mock(PathMappingContext.class);
        when(json.getMethod()).thenReturn(Controller.class.getMethod("api"));
        // getUserClass() 返回 Class<?>，thenReturn 无法过泛型捕获，改用 doReturn
        doReturn(Controller.class).when(json).getUserClass();
        PathMappingContext nonString = mock(PathMappingContext.class);
        when(nonString.getMethod()).thenReturn(Controller.class.getMethod("count"));
        mappingRegistry.registerMapping(json);
        mappingRegistry.registerMapping(nonString);

        registry.initWithWebContext(webContext);
        registry.initComponentPhase1();
        // 注册/组件初始化期间也可能读过这两个 mapping，只统计检测阶段
        clearInvocations(json, nonString);
        assertDoesNotThrow(registry::initComponentPhase3);

        verify(mappingRegistry, times(1)).getMappingContextList();
        // 非 String 返回值应在第一个条件短路，无需判定注解（覆盖筛选条件的 false 分支）
        verify(nonString).getMethod();
        verify(nonString, never()).getUserClass();
        // @ResponseBody 方法在第二条件被排除；若误入 viewMethods.add 会再取一次 userClass
        verify(json, times(2)).getMethod();
        verify(json, times(1)).getUserClass();
    }

    @Test
    void initComponentPhase3_checkOnStartupDisabled_returnsEarly() throws Exception {
        ApplicationProperties disabledProps = mock(ApplicationProperties.class);
        when(disabledProps.get(PropertiesConstant.CONTEXT_PATH, "/")).thenReturn("/");
        when(disabledProps.getBoolean(PropertiesConstant.CHECK_ON_STARTUP, true)).thenReturn(false);
        WebContext context = new WebContext(mock(DispatcherHandler.class), disabledProps);
        ApplicationContext appCtx = mock(ApplicationContext.class);
        when(appCtx.getBeansOfType(any())).thenReturn(Collections.emptyMap());
        context.setCtx(appCtx);

        MappingRegistry mappings = spy(new MappingRegistry());
        context.registerWebComponent(mappings);
        ViewResolverRegistry reg = new ViewResolverRegistry();
        reg.registerWebComponent(enabledResolver("enabledResolver"));
        reg.initWithWebContext(context);
        reg.initComponentPhase1();
        assertDoesNotThrow(reg::initComponentPhase3);
        verify(disabledProps, atLeastOnce()).getBoolean(PropertiesConstant.CHECK_ON_STARTUP, true);
        verify(mappings, never()).getMappingContextList();
    }

    @Test
    void isViewNameMethod_syncAndAsyncString_areViewMethods() throws Exception {
        class Controller {
            public String sync() {
                return "home";
            }

            public DeferredResult<String> deferred() {
                return null;
            }

            public Callable<String> callable() {
                return null;
            }

            public CompletionStage<String> stage() {
                return null;
            }

            public CompletableFuture<String> future() {
                return null;
            }

            public WebAsyncTask<String> asyncTask() {
                return null;
            }

            public ListenableFuture<String> listenable() {
                return null;
            }

            public DeferredResult<Integer> deferredNonString() {
                return null;
            }

            public DeferredResult rawDeferred() {
                return null;
            }

            public int primitive() {
                return 1;
            }
        }

        assertTrue(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("sync")));
        assertTrue(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("deferred")));
        assertTrue(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("callable")));
        assertTrue(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("stage")));
        assertTrue(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("future")));
        assertTrue(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("asyncTask")));
        assertTrue(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("listenable")));

        assertFalse(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("deferredNonString")),
                "异步内层泛型不是 String 时不得当作视图方法");
        assertFalse(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("rawDeferred")),
                "异步泛型无法解析为 String 时不得当作视图方法");
        assertFalse(ViewResolverRegistry.isViewNameMethod(Controller.class.getMethod("primitive")));
    }

    @Test
    void invalidateViewCaches_invokesAllRegisteredResolvers() {
        ViewResolver r1 = mock(ViewResolver.class);
        when(r1.getComponentName()).thenReturn("r1");
        ViewResolver r2 = mock(ViewResolver.class);
        when(r2.getComponentName()).thenReturn("r2");
        registry.registerWebComponent(r1);
        registry.registerWebComponent(r2);
        registry.initWithWebContext(webContext);

        registry.invalidateViewCaches();

        verify(r1).invalidateCache();
        verify(r2).invalidateCache();
    }
}
