package io.springperf.web.support;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.arg.ArgumentResolverRegistry;
import io.springperf.web.core.async.AsyncSupportRegistry;
import io.springperf.web.core.cors.CorsRegistry;
import io.springperf.web.core.exception.ExceptionRegistry;
import io.springperf.web.core.filter.DispatcherType;
import io.springperf.web.core.filter.WebFilterRegistry;
import io.springperf.web.core.interceptor.HandlerInterceptor;
import io.springperf.web.core.interceptor.InterceptorRegistry;
import io.springperf.web.core.mapping.MappingRegistry;
import io.springperf.web.core.mapping.MappingResult;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.core.metrics.WebMetrics;
import io.springperf.web.core.pool.BizPoolRegistry;
import io.springperf.web.core.retval.ReturnValueResolverRegistry;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.ForwardWebServerHttpRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SupportDispatcherHandlerDispatchTest {

    @Mock WebContext webContext;
    @Mock MappingRegistry mappingRegistry;
    @Mock ExceptionRegistry exceptionRegistry;
    @Mock ArgumentResolverRegistry argumentResolverRegistry;
    @Mock ReturnValueResolverRegistry returnValueResolverRegistry;
    @Mock CorsRegistry corsRegistry;
    @Mock InterceptorRegistry interceptorRegistry;
    @Mock BizPoolRegistry bizPoolRegistry;
    @Mock AsyncSupportRegistry asyncSupportRegistry;
    @Mock WebFilterRegistry webFilterRegistry;
    @Mock WebMetrics metrics;
    @Mock WebServerHttpRequest req;
    @Mock WebServerHttpResponse resp;
    @Mock RequestContext requestContext;
    @Mock PathMappingContext pathContext;

    private SupportDispatcherHandler handler;

    @SuppressWarnings({"rawtypes", "unchecked"})
    @BeforeEach
    void setUp() {
        lenient().when(webContext.getWebComponentWithDefault(eq(MappingRegistry.class), any(MappingRegistry.class)))
                .thenReturn(mappingRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(ExceptionRegistry.class), any(ExceptionRegistry.class)))
                .thenReturn(exceptionRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(ArgumentResolverRegistry.class), any(ArgumentResolverRegistry.class)))
                .thenReturn(argumentResolverRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(ReturnValueResolverRegistry.class), any(ReturnValueResolverRegistry.class)))
                .thenReturn(returnValueResolverRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(CorsRegistry.class), any(CorsRegistry.class)))
                .thenReturn(corsRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(InterceptorRegistry.class), any(InterceptorRegistry.class)))
                .thenReturn(interceptorRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(BizPoolRegistry.class), any(BizPoolRegistry.class)))
                .thenReturn(bizPoolRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(AsyncSupportRegistry.class), any(AsyncSupportRegistry.class)))
                .thenReturn(asyncSupportRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(WebFilterRegistry.class), any(WebFilterRegistry.class)))
                .thenReturn(webFilterRegistry);
        lenient().when(webContext.getWebComponentWithDefault(eq(WebMetrics.class), any()))
                .thenReturn(metrics);

        handler = new SupportDispatcherHandler();
        handler.initWithWebContext(webContext);

        lenient().when(req.getRequestContext()).thenReturn(requestContext);
        lenient().when(req.getMethodValue()).thenReturn("GET");
        lenient().when(req.getURI()).thenReturn(java.net.URI.create("http://localhost/original"));
        lenient().when(resp.getStatus()).thenReturn(HttpStatus.OK);
    }

    private void resetThreadLocals() {
        RequestContextHolder.resetRequestAttributes();
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void getOrder_usesLowestPrecedenceMinusOffset() {
        assertEquals(org.springframework.core.Ordered.LOWEST_PRECEDENCE - 30000, handler.getOrder());
    }

    @Test
    void forward_notFoundPath_handlesNoFullMatchAndRestoresContext() throws Exception {
        resetThreadLocals();
        when(mappingRegistry.mapping(any())).thenReturn(MappingResult.notFound());

        handler.forward(req, resp, "/missing");

        // 全 any() 只证明「调用过」：必须锁定 forward 传给路由/异常处理的是改写过路径的包装请求
        ArgumentCaptor<WebServerHttpRequest> forwardedReq = ArgumentCaptor.forClass(WebServerHttpRequest.class);
        verify(mappingRegistry).mapping(forwardedReq.capture());
        assertInstanceOf(ForwardWebServerHttpRequest.class, forwardedReq.getValue());
        assertEquals("/missing", forwardedReq.getValue().getPath(), "forward 必须以目标路径重新做路由匹配");
        verify(exceptionRegistry).handle(any(Throwable.class),
                isA(ForwardWebServerHttpRequest.class), same(resp));
        verify(interceptorRegistry).afterCompletion(isA(ForwardWebServerHttpRequest.class), same(resp), any());
        assertNull(RequestContextHolder.getRequestAttributes(), "forward 后应清理 RequestContextHolder");
        assertNull(LocaleContextHolder.getLocaleContext(), "forward 后应清理 LocaleContextHolder");
    }

    @Test
    void forward_matchedPath_dispatchesThroughDoHandle() throws Exception {
        resetThreadLocals();
        MappingResult matched = MappingResult.matched(pathContext);
        when(mappingRegistry.mapping(any())).thenReturn(matched);
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(interceptorRegistry.preHandle(any(), any())).thenReturn(true);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);
        when(pathContext.getPathRule()).thenReturn("/target");

        handler.forward(req, resp, "/target");

        ArgumentCaptor<WebServerHttpRequest> forwardedReq = ArgumentCaptor.forClass(WebServerHttpRequest.class);
        verify(mappingRegistry).mapping(forwardedReq.capture());
        assertInstanceOf(ForwardWebServerHttpRequest.class, forwardedReq.getValue());
        assertEquals("/target", forwardedReq.getValue().getPath(), "命中路径也必须以目标路径参与路由");
        verify(returnValueResolverRegistry).resolveReturnValue(any(), eq(pathContext),
                isA(ForwardWebServerHttpRequest.class), same(resp));
        verify(interceptorRegistry).postHandle(isA(ForwardWebServerHttpRequest.class), same(resp), any());
        verify(interceptorRegistry).afterCompletion(isA(ForwardWebServerHttpRequest.class), same(resp), any());
        assertNull(RequestContextHolder.getRequestAttributes());
    }

    /** 真实 MappingRegistry.mapping() 会把结果写入请求属性，mock 必须用相同副作用才能覆盖恢复逻辑。 */
    private void stubMappingResultStorage(MappingResult target) {
        Map<RequestAttribute<?>, Object> attributes = new HashMap<>();
        doAnswer(inv -> attributes.get(inv.getArgument(0))).when(requestContext)
                .getAttribute(any(RequestAttribute.class));
        doAnswer(inv -> {
            attributes.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());
        doAnswer(inv -> {
            MappingResult.set((WebServerHttpRequest) inv.getArgument(0), target);
            return target;
        }).when(mappingRegistry).mapping(any());
    }

    private void stubSuccessfulDispatch() throws Throwable {
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(interceptorRegistry.preHandle(any(), any())).thenReturn(true);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);
    }

    @Test
    void forward_restoresOuterMappingResult() throws Throwable {
        resetThreadLocals();
        MappingResult outer = MappingResult.matched(mock(PathMappingContext.class));
        stubMappingResultStorage(MappingResult.matched(pathContext));
        MappingResult.set(req, outer);
        when(pathContext.getPathRule()).thenReturn("/target");
        stubSuccessfulDispatch();

        handler.forward(req, resp, "/target");

        assertSame(outer, MappingResult.get(req), "forward 结束后外层请求的 MappingResult 不应被目标映射覆盖");
    }

    @Test
    void include_restoresOuterMappingResult() throws Throwable {
        resetThreadLocals();
        MappingResult outer = MappingResult.matched(mock(PathMappingContext.class));
        stubMappingResultStorage(MappingResult.matched(pathContext));
        MappingResult.set(req, outer);
        when(pathContext.getPathRule()).thenReturn("/fragment");
        when(pathContext.invoke(any(), any(), any())).thenReturn("fragment");
        stubSuccessfulDispatch();

        handler.include(req, resp, "/fragment");

        assertSame(outer, MappingResult.get(req), "include 结束后外层请求的 MappingResult 不应被目标映射覆盖");
    }

    @Test
    void forward_filterChainFailure_completesExceptionAndReleasesContext() throws Throwable {
        resetThreadLocals();
        when(mappingRegistry.mapping(any())).thenReturn(MappingResult.matched(pathContext));
        RuntimeException failure = new RuntimeException("filter boom");
        doThrow(failure).when(webFilterRegistry).doFilter(any(), any(), eq(DispatcherType.FORWARD));

        handler.forward(req, resp, "/target", DispatcherType.FORWARD);

        verify(exceptionRegistry).handle(same(failure), isA(ForwardWebServerHttpRequest.class), same(resp));
        verify(interceptorRegistry).afterCompletion(isA(ForwardWebServerHttpRequest.class), same(resp), same(failure));
        assertNull(RequestContextHolder.getRequestAttributes(), "异常收尾后不得残留线程上下文");
    }

    @Test
    void forward_restoresPreExistingContextHolders() throws Exception {
        ServletRequestAttributes savedAttrs = new ServletRequestAttributes(
                new io.springperf.web.support.servlet.PerfHttpServletRequest(req),
                new io.springperf.web.support.servlet.PerfHttpServletResponse(resp));
        RequestContextHolder.setRequestAttributes(savedAttrs);
        LocaleContextHolder.setLocaleContext(new org.springframework.context.i18n.SimpleLocaleContext(java.util.Locale.US));
        when(mappingRegistry.mapping(any())).thenReturn(MappingResult.notFound());

        handler.forward(req, resp, "/missing");

        assertSame(savedAttrs, RequestContextHolder.getRequestAttributes(), "forward 应恢复调用前的 RequestAttributes");
        assertEquals(java.util.Locale.US, LocaleContextHolder.getLocale(), "forward 应恢复调用前的 LocaleContext");
    }

    @Test
    void include_notFoundPath_wrapsResponseAndHandlesNoFullMatch() throws Exception {
        resetThreadLocals();
        when(mappingRegistry.mapping(any())).thenReturn(MappingResult.notFound());

        handler.include(req, resp, "/fragment");

        ArgumentCaptor<WebServerHttpRequest> includedReq = ArgumentCaptor.forClass(WebServerHttpRequest.class);
        verify(mappingRegistry).mapping(includedReq.capture());
        assertInstanceOf(ForwardWebServerHttpRequest.class, includedReq.getValue());
        assertEquals("/fragment", includedReq.getValue().getPath(), "include 必须以目标路径重新做路由匹配");
        // include 必须把「阻止 flush 的包装响应」传下去，直接传原始 resp 会让目标提交外层响应
        verify(exceptionRegistry).handle(any(Throwable.class),
                isA(ForwardWebServerHttpRequest.class), argThat(r -> r != resp));
        assertNull(RequestContextHolder.getRequestAttributes());
    }

    @Test
    void include_matchedPath_invokesTargetAndKeepsOriginalStatus() throws Throwable {
        resetThreadLocals();
        MappingResult matched = MappingResult.matched(pathContext);
        when(mappingRegistry.mapping(any())).thenReturn(matched);
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(interceptorRegistry.preHandle(any(), any())).thenReturn(true);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);
        when(pathContext.getPathRule()).thenReturn("/fragment");
        when(pathContext.invoke(any(), any(), any())).thenReturn("fragment-result");

        handler.include(req, resp, "/fragment");

        org.mockito.ArgumentCaptor<WebServerHttpResponse> wrapped = org.mockito.ArgumentCaptor
                .forClass(WebServerHttpResponse.class);
        verify(returnValueResolverRegistry).resolveReturnValue(any(), eq(pathContext), any(), wrapped.capture());
        assertNotSame(resp, wrapped.getValue(), "include 必须使用包装响应");
        wrapped.getValue().setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
        verify(resp, never()).setStatusCode(any(org.springframework.http.HttpStatus.class));
        assertNull(RequestContextHolder.getRequestAttributes());
    }

    @Test
    void initContextHolders_createsServletWrappersWithoutSessionFlushListener() {
        resetThreadLocals();
        when(requestContext.getAttribute(io.springperf.web.support.servlet.ServletAttribute.getAttributeKey()))
                .thenReturn(null);

        boolean result = handler.initContextHolders(req, resp);

        assertTrue(result);
        assertNotNull(RequestContextHolder.getRequestAttributes(), "initContextHolders 应初始化 RequestContextHolder");
        assertInstanceOf(ServletRequestAttributes.class, RequestContextHolder.getRequestAttributes());
        // 无会话请求不再无条件注册 flush 监听器；有 session 时由 PerfHttpServletRequest 按需注册
        verify(resp, never()).addWriteRespEventListener(any());
    }

    @Test
    void removeContextHolders_resetsRequestContextAndLocale() {
        resetThreadLocals();
        when(requestContext.getAttribute(io.springperf.web.support.servlet.ServletAttribute.getAttributeKey()))
                .thenReturn(null);

        handler.initContextHolders(req, resp);
        assertNotNull(RequestContextHolder.getRequestAttributes());

        handler.removeContextHolders(req, resp);
        assertNull(RequestContextHolder.getRequestAttributes());
        assertNull(LocaleContextHolder.getLocaleContext());
    }

    @Test
    void buildRequestAttributes_withExistingAdapterContext_reusesWrappers() {
        io.springperf.web.support.servlet.context.ServletAdapterContext adapterContext =
                mock(io.springperf.web.support.servlet.context.ServletAdapterContext.class);
        io.springperf.web.support.servlet.PerfHttpServletRequest pReq =
                mock(io.springperf.web.support.servlet.PerfHttpServletRequest.class);
        io.springperf.web.support.servlet.PerfHttpServletResponse pResp =
                mock(io.springperf.web.support.servlet.PerfHttpServletResponse.class);
        when(requestContext.getAttribute(io.springperf.web.support.servlet.ServletAttribute.getAttributeKey()))
                .thenReturn(adapterContext);
        when(adapterContext.getRequest()).thenReturn(pReq);
        when(adapterContext.getResponse()).thenReturn(pResp);

        ServletRequestAttributes attrs = handler.buildRequestAttributes(req, resp);

        assertSame(pReq, attrs.getRequest());
        assertSame(pResp, attrs.getResponse());
    }

    // ==================== 嵌套派发：真实拦截器链 / 405 候选数组 ====================

    /** 按属性实例索引的真实属性表（MappingResult、拦截器缓存、405 候选数组都走这里）。 */
    private Map<RequestAttribute<?>, Object> bindAttributes() {
        Map<RequestAttribute<?>, Object> attributes = new HashMap<>();
        lenient().when(requestContext.getAttribute(any(RequestAttribute.class)))
                .thenAnswer(inv -> attributes.get(inv.getArgument(0)));
        lenient().doAnswer(inv -> {
            attributes.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());
        return attributes;
    }

    /** 计数拦截器：断言「谁被调用、调用几次」，比断言缓存里存了什么更接近真实行为。 */
    private static final class CountingInterceptor implements HandlerInterceptor {
        private int preHandle;
        private int postHandle;
        private int afterCompletion;

        @Override
        public boolean preHandle(WebServerHttpRequest request, WebServerHttpResponse response, Object handler) {
            preHandle++;
            return true;
        }

        @Override
        public void postHandle(WebServerHttpRequest request, WebServerHttpResponse response, Object handler,
                Object result) {
            postHandle++;
        }

        @Override
        public void afterCompletion(WebServerHttpRequest request, WebServerHttpResponse response, Object handler,
                Throwable ex) {
            afterCompletion++;
        }
    }

    @Test
    void forward_realRegistry_runsTargetInterceptorsAndDoesNotReplayOuterOnes() throws Throwable {
        resetThreadLocals();
        bindAttributes();
        CountingInterceptor outer = new CountingInterceptor();
        CountingInterceptor target = new CountingInterceptor();
        InterceptorRegistry realRegistry = new InterceptorRegistry();
        org.springframework.test.util.ReflectionTestUtils.setField(handler, "interceptorRegistry", realRegistry);
        // 外层派发已解析过自己的列表
        realRegistry.swapInterceptors(req, java.util.Collections.singletonList(outer));

        MappingResult matched = MappingResult.matched(pathContext);
        when(pathContext.getCachedInterceptors()).thenReturn(java.util.Collections.singletonList(target));
        when(pathContext.getPathRule()).thenReturn("/target");
        when(pathContext.invoke(any(), any(), any())).thenReturn("ok");
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);
        doAnswer(inv -> {
            MappingResult.set((WebServerHttpRequest) inv.getArgument(0), matched);
            return matched;
        }).when(mappingRegistry).mapping(any());

        handler.forward(req, resp, "/target");

        assertEquals(1, target.preHandle, "内层必须执行目标 handler 的拦截器");
        assertEquals(1, target.postHandle, "目标拦截器的 postHandle 必须在内层派发时执行");
        assertEquals(1, target.afterCompletion, "目标拦截器的 afterCompletion 必须在内层派发时执行");
        assertEquals(0, outer.preHandle, "外层列表不得在内层重放");
        assertEquals(0, outer.postHandle);
        assertEquals(0, outer.afterCompletion);
        assertEquals(java.util.Collections.singletonList(outer), realRegistry.currentInterceptors(req),
                "返回后必须把外层列表换回去，供外层 postHandle/afterCompletion 使用");
    }

    @Test
    void forward_restoresOuterPathMatchedContexts() throws Throwable {
        resetThreadLocals();
        bindAttributes();
        PathMappingContext[] outerMatched = { mock(PathMappingContext.class) };
        PathMappingContext[] innerMatched = { mock(PathMappingContext.class) };
        PathMappingContext.setMatchPathMappingContexts(req, outerMatched);
        MappingResult matched = MappingResult.matched(pathContext);
        doAnswer(inv -> {
            // 真实 MappingRegistry 的 router 会把目标路径的候选数组写到请求上
            PathMappingContext.setMatchPathMappingContexts(inv.getArgument(0), innerMatched);
            MappingResult.set((WebServerHttpRequest) inv.getArgument(0), matched);
            return matched;
        }).when(mappingRegistry).mapping(any());

        handler.forward(req, resp, "/target", DispatcherType.FORWARD);

        assertSame(outerMatched, PathMappingContext.getMatchPathMappingContexts(req),
                "内层 router 覆写的 405/预检候选数组必须还原成外层的");
    }
}
