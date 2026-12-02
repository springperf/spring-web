package io.springperf.web.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.arg.ArgumentResolverRegistry;
import io.springperf.web.core.async.AsyncSupportRegistry;
import io.springperf.web.core.async.PerfAsyncWebRequest;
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
import io.springperf.web.http.WebServerHttpResponseWrapper;

class DispatcherHandlerTest {

    private DispatcherHandler handler;
    private WebContext webContext;
    private MappingRegistry mappingRegistry;
    private ExceptionRegistry exceptionRegistry;
    private ArgumentResolverRegistry argumentResolverRegistry;
    private ReturnValueResolverRegistry returnValueResolverRegistry;
    private CorsRegistry corsRegistry;
    private InterceptorRegistry interceptorRegistry;
    private BizPoolRegistry bizPoolRegistry;
    private AsyncSupportRegistry asyncSupportRegistry;
    private WebFilterRegistry webFilterRegistry;
    private WebMetrics metrics;

    private WebServerHttpRequest createRequest() {
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        RequestContext reqCtx = mock(RequestContext.class);
        when(req.getRequestContext()).thenReturn(reqCtx);
        // 模拟 fastAttributes 以支持 RequestAttribute 存取；按 value 类型索引，避免依赖属性常量本身
        Map<Class<?>, Object> fastAttrs = new HashMap<>();
        when(reqCtx.getAttribute(any(RequestAttribute.class)))
                .thenAnswer(inv -> fastAttrs.get(((RequestAttribute<?>) inv.getArgument(0)).getType()));
        doAnswer(inv -> {
            fastAttrs.put(((RequestAttribute<?>) inv.getArgument(0)).getType(), inv.getArgument(1));
            return null;
        }).when(reqCtx).setAttribute(any(RequestAttribute.class), any());
        return req;
    }

    private void bindAsyncRequest(WebServerHttpRequest req, PerfAsyncWebRequest asyncWebRequest) {
        req.getRequestContext().setAttribute(RequestAttribute.createAttribute(PerfAsyncWebRequest.class),
                asyncWebRequest);
    }

    /** 绑定一个携带指定并发结果的异步持有者：异步链末端从该对象读取结果。 */
    private void bindAsyncResult(WebServerHttpRequest req, Object result) {
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.getConcurrentResult()).thenReturn(result);
        bindAsyncRequest(req, asyncWebRequest);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        handler = new DispatcherHandler();
        webContext = mock(WebContext.class);
        mappingRegistry = mock(MappingRegistry.class);
        exceptionRegistry = mock(ExceptionRegistry.class);
        argumentResolverRegistry = mock(ArgumentResolverRegistry.class);
        returnValueResolverRegistry = mock(ReturnValueResolverRegistry.class);
        corsRegistry = mock(CorsRegistry.class);
        interceptorRegistry = mock(InterceptorRegistry.class);
        bizPoolRegistry = mock(BizPoolRegistry.class);
        asyncSupportRegistry = mock(AsyncSupportRegistry.class);
        webFilterRegistry = mock(WebFilterRegistry.class);
        metrics = mock(WebMetrics.class);

        when(webContext.getWebComponentWithDefault(eq(MappingRegistry.class), any(MappingRegistry.class)))
                .thenReturn(mappingRegistry);
        when(webContext.getWebComponentWithDefault(eq(ExceptionRegistry.class), any(ExceptionRegistry.class)))
                .thenReturn(exceptionRegistry);
        when(webContext.getWebComponentWithDefault(eq(ArgumentResolverRegistry.class),
                any(ArgumentResolverRegistry.class))).thenReturn(argumentResolverRegistry);
        when(webContext.getWebComponentWithDefault(eq(ReturnValueResolverRegistry.class),
                any(ReturnValueResolverRegistry.class))).thenReturn(returnValueResolverRegistry);
        when(webContext.getWebComponentWithDefault(eq(CorsRegistry.class), any(CorsRegistry.class)))
                .thenReturn(corsRegistry);
        when(webContext.getWebComponentWithDefault(eq(InterceptorRegistry.class), any(InterceptorRegistry.class)))
                .thenReturn(interceptorRegistry);
        when(webContext.getWebComponentWithDefault(eq(BizPoolRegistry.class), any(BizPoolRegistry.class)))
                .thenReturn(bizPoolRegistry);
        when(webContext.getWebComponentWithDefault(eq(AsyncSupportRegistry.class), any(AsyncSupportRegistry.class)))
                .thenReturn(asyncSupportRegistry);
        when(webContext.getWebComponentWithDefault(eq(WebFilterRegistry.class), any(WebFilterRegistry.class)))
                .thenReturn(webFilterRegistry);
        when(webContext.getWebComponentWithDefault(eq(WebMetrics.class), any())).thenReturn(metrics);

        // doFilter 模拟：新流程中 DefaultFilterChain 调用 handleAfterFilter
        doAnswer(invocation -> {
            WebServerHttpRequest req = invocation.getArgument(0);
            WebServerHttpResponse resp = invocation.getArgument(1);
            MappingResult mr = MappingResult.get(req);
            if (mr != null) {
                handler.handleAfterFilter(req, resp, mr);
            }
            return null;
        }).when(webFilterRegistry).doFilter(any(), any());

        // doAsyncFilter 默认模拟：异步结果链末端固定回调 handler 的处理主体；
        // 专门断言链行为的用例会在各自方法里重新 stub（含抛异常场景）。
        doAnswer(invocation -> {
            handler.asyncDispatchBody(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(webFilterRegistry).doAsyncFilter(any(), any());

        handler.initWithWebContext(webContext);
    }

    // ==================== handle() ====================

    @Test
    void handle_mappingFound_processesRequest() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(mappingRegistry.mapping(req)).thenReturn(matched);
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(interceptorRegistry.preHandle(any(), any())).thenReturn(true);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);

        handler.handle(req, resp);

        verify(interceptorRegistry).preHandle(req, resp);
    }

    @Test
    void handle_mappingNotFound_sends404() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        MappingResult notFound = MappingResult.notFound();
        MappingResult.set(req, notFound);
        when(mappingRegistry.mapping(req)).thenReturn(notFound);

        handler.handle(req, resp);

        verify(exceptionRegistry).handle(any(ResponseStatusException.class), eq(req), eq(resp));
        verify(interceptorRegistry).afterCompletion(eq(req), eq(resp), any(ResponseStatusException.class));
    }

    @Test
    void handle_methodMismatch_sends405() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        MappingResult pathMatched = MappingResult.pathMatched(new PathMappingContext[0], true);
        MappingResult.set(req, pathMatched);
        when(mappingRegistry.mapping(req)).thenReturn(pathMatched);

        handler.handle(req, resp);

        verify(exceptionRegistry).handle(any(ResponseStatusException.class), eq(req), eq(resp));
        verify(interceptorRegistry).afterCompletion(eq(req), eq(resp), any(ResponseStatusException.class));
    }

    @Test
    void handle_two404s_useDistinctExceptionInstances() {
        ArgumentCaptor<ResponseStatusException> captor = ArgumentCaptor.forClass(ResponseStatusException.class);

        for (int i = 0; i < 2; i++) {
            WebServerHttpRequest req = createRequest();
            WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
            MappingResult notFound = MappingResult.notFound();
            MappingResult.set(req, notFound);
            when(mappingRegistry.mapping(req)).thenReturn(notFound);

            handler.handle(req, resp);
        }

        verify(exceptionRegistry, times(2)).handle(captor.capture(), any(), any());
        List<ResponseStatusException> captured = captor.getAllValues();
        assertNotSame(captured.get(0), captured.get(1),
                "404 exceptions must be distinct instances — no shared singleton that risks cross-request state pollution");
    }

    @Test
    void handle_withExecutor_offloadsToThreadPool() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(mappingRegistry.mapping(req)).thenReturn(matched);
        ExecutorService executor = mock(ExecutorService.class);
        when(bizPoolRegistry.determinePool(req, matched)).thenReturn(executor);

        handler.handle(req, resp);

        verify(req).acquire();
        verify(executor).execute(any(Runnable.class));
    }

    @Test
    void handle_withoutExecutor_processesSynchronously() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(mappingRegistry.mapping(req)).thenReturn(matched);
        when(bizPoolRegistry.determinePool(req, matched)).thenReturn(null);
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(interceptorRegistry.preHandle(any(), any())).thenReturn(true);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);

        handler.handle(req, resp);

        verify(interceptorRegistry).preHandle(req, resp);
    }

    @Test
    void httpHandle_delegatesToHandle() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(mappingRegistry.mapping(req)).thenReturn(matched);
        when(bizPoolRegistry.determinePool(req, matched)).thenReturn(null);
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(interceptorRegistry.preHandle(any(), any())).thenReturn(true);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);

        handler.httpHandle(req, resp);

        verify(mappingRegistry).mapping(req);
    }

    // ==================== handleCorsPreflight() ====================

    @Test
    void handleCorsPreflight_corsProcessed_writesAndFlushes() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(true);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(resp.getBody()).thenReturn(body);

        handler.handleCorsPreflight(req, resp);

        verify(corsRegistry).corsHandle(req, resp);
        verify(resp).flush();
        assertEquals(0, body.size(), "预检响应体应为空");
    }

    @Test
    void handleCorsPreflight_corsNotHandled_noFlush() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);

        handler.handleCorsPreflight(req, resp);

        verify(corsRegistry).corsHandle(req, resp);
        verify(resp, never()).flush();
    }

    // ==================== doHandle() ====================

    @Test
    void doHandle_corsHandled_returnsEarly() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(true);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);

        handler.doHandle(req, resp, mappingContext);

        // CORS handles the request, then finally still calls invokeWithRealResult
        verify(corsRegistry).corsHandle(req, resp);
        verifyNoInteractions(argumentResolverRegistry);
    }

    @Test
    void doHandle_preHandleReturnsFalse_returnsEarly() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(false);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);

        handler.doHandle(req, resp, mappingContext);

        // 提前返回：收尾 flush 必须发生，处理器绝不能被调用
        verify(resp).flush();
        verify(mappingContext, never()).invoke(any(), any(), any());
        verifyNoInteractions(argumentResolverRegistry);
    }

    @Test
    void doHandle_preHandleReturnsFalse_skipsPostHandleAndAfterCompletion() throws Exception {
        // 回归 #41：preHandle=false 时 DispatcherHandler 不得再经 finally 的
        // invokeWithRealResult 对拦截器全量回调 postHandle/afterCompletion
        // （对齐 Spring HandlerExecutionChain.applyPreHandle 返回 false 后 doDispatch
        // 直接 return，无二次回调）。修复前已通过 preHandle 的拦截器被 afterCompletion
        // 双调、未进入的拦截器误收回调。
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(false);
        when(req.getMethodValue()).thenReturn("GET");
        when(mappingContext.getPathRule()).thenReturn("/api/x");
        when(resp.getStatus()).thenReturn(HttpStatus.UNAUTHORIZED);

        handler.doHandle(req, resp, mappingContext);

        verify(interceptorRegistry, never()).postHandle(any(), any(), any());
        verify(interceptorRegistry, never()).afterCompletion(any(), any(), any());
        // metrics 记录行为保持不变（preHandle=false 仍记录）
        verify(metrics).recordRequest(eq("GET"), eq("/api/x"), eq(401), anyLong());
    }

    @Test
    void doHandle_normalFlow_invokesHandlerAndResolvesReturnValue() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        Object[] args = new Object[] {};
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp)).thenReturn(args);
        Object result = new Object();
        when(mappingContext.invoke(args, req, resp)).thenReturn(result);

        handler.doHandle(req, resp, mappingContext);

        verify(returnValueResolverRegistry).resolveReturnValue(result, mappingContext, req, resp);
    }

    @Test
    void doHandle_exceptionDuringProcessing_caughtByExceptionRegistry() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp))
                .thenThrow(new RuntimeException("test error"));

        handler.doHandle(req, resp, mappingContext);

        verify(exceptionRegistry).handle(any(RuntimeException.class), eq(req), eq(resp));
    }

    // ==================== doHandle() — metrics recording ====================

    @Test
    void doHandle_normalFlow_recordsMetrics() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(req.getMethodValue()).thenReturn("GET");
        when(mappingContext.getPathRule()).thenReturn("/api/users/{id}");
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        Object[] args = new Object[] {};
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp)).thenReturn(args);
        when(mappingContext.invoke(args, req, resp)).thenReturn(new Object());

        handler.doHandle(req, resp, mappingContext);

        verify(metrics).recordRequest(eq("GET"), eq("/api/users/{id}"), eq(200), anyLong());
    }

    @Test
    void doHandle_exception_recordsMetrics() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(req.getMethodValue()).thenReturn("GET");
        when(mappingContext.getPathRule()).thenReturn("/api/users/{id}");
        when(resp.getStatus()).thenReturn(HttpStatus.INTERNAL_SERVER_ERROR);
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp))
                .thenThrow(new RuntimeException("test error"));

        handler.doHandle(req, resp, mappingContext);

        verify(metrics).recordRequest(eq("GET"), eq("/api/users/{id}"), eq(500), anyLong());
    }

    @Test
    void doHandle_asyncRequest_doesNotRecordMetrics() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        Object[] args = new Object[] {};
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp)).thenReturn(args);
        when(mappingContext.invoke(args, req, resp)).thenReturn(new Object());

        // 模拟异步请求
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.isAsyncStarted()).thenReturn(true);
        bindAsyncRequest(req, asyncWebRequest);

        handler.doHandle(req, resp, mappingContext);

        verify(metrics, never()).recordRequest(any(), any(), anyInt(), anyLong());
        verify(interceptorRegistry).afterConcurrentHandlingStarted(req, resp);
    }

    // ==================== asyncDispatch() — metrics recording ====================

    @Test
    void asyncDispatch_concurrentResultNormal_recordsEndToEndMetrics() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(req.getMethodValue()).thenReturn("GET");
        when(mappingContext.getPathRule()).thenReturn("/api/users/{id}");
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        Object[] args = new Object[] {};
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp)).thenReturn(args);
        when(mappingContext.invoke(args, req, resp)).thenReturn(new Object());

        // 模拟异步请求
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.isAsyncStarted()).thenReturn(true);
        bindAsyncRequest(req, asyncWebRequest);
        Object concurrentResult = new Object();
        when(asyncWebRequest.getConcurrentResult()).thenReturn(concurrentResult);
        when(asyncWebRequest.hasMetricsStart()).thenReturn(true);
        when(asyncWebRequest.getMetricsStartNanos()).thenReturn(100L);

        // Step 1: doHandle — 存储 start time，不记录 metrics
        when(metrics.getNanoTime()).thenReturn(100L);
        handler.doHandle(req, resp, mappingContext);

        verify(metrics, never()).recordRequest(any(), any(), anyInt(), anyLong());

        // Step 2: asyncDispatch — 取出 start time，记录端到端耗时
        when(metrics.getNanoTime()).thenReturn(500L);
        handler.asyncDispatch(req, resp);

        verify(metrics).recordRequest("GET", "/api/users/{id}", 200, 400L);
        verify(returnValueResolverRegistry).resolveReturnValue(concurrentResult, mappingContext, req, resp);
    }

    @Test
    void doHandle_asyncRequest_capturesDispatchStateBeforeHandover() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        Object[] args = new Object[] {};
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp)).thenReturn(args);
        when(mappingContext.invoke(args, req, resp)).thenReturn(new Object());
        List<HandlerInterceptor> resolved = java.util.Collections.singletonList(mock(HandlerInterceptor.class));
        when(interceptorRegistry.currentInterceptors(req)).thenReturn(resolved);

        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.isAsyncStarted()).thenReturn(true);
        bindAsyncRequest(req, asyncWebRequest);

        handler.doHandle(req, resp, mappingContext);

        // 快照必须发生在交棒前：此后 forward/include 的 finally 会把请求级状态还原成外层
        verify(asyncWebRequest).captureDispatchState(matched, resolved);
    }

    @Test
    void asyncDispatchBody_appliesCapturedStateAndRestoresAfterwards() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        when(req.getMethodValue()).thenReturn("GET");
        PathMappingContext outerCtx = mock(PathMappingContext.class);
        PathMappingContext targetCtx = mock(PathMappingContext.class);
        when(targetCtx.getPathRule()).thenReturn("/forward/target");
        MappingResult outer = MappingResult.matched(outerCtx);
        MappingResult target = MappingResult.matched(targetCtx);
        MappingResult.set(req, outer);

        List<HandlerInterceptor> targetInterceptors = java.util.Collections.singletonList(mock(HandlerInterceptor.class));
        List<HandlerInterceptor> outerInterceptors = java.util.Collections.singletonList(mock(HandlerInterceptor.class));
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.hasDispatchState()).thenReturn(true);
        when(asyncWebRequest.getDispatchMapping()).thenReturn(target);
        when(asyncWebRequest.getDispatchInterceptors()).thenReturn(targetInterceptors);
        Object concurrentResult = new Object();
        when(asyncWebRequest.getConcurrentResult()).thenReturn(concurrentResult);
        when(interceptorRegistry.swapInterceptors(req, targetInterceptors)).thenReturn(outerInterceptors);
        bindAsyncRequest(req, asyncWebRequest);

        handler.asyncDispatchBody(req, resp);

        // 重放必须按「发起异步那次派发」的映射解析返回值，而不是被 finally 还原后的外层映射
        verify(returnValueResolverRegistry).resolveReturnValue(concurrentResult, targetCtx, req, resp);
        org.mockito.InOrder order = inOrder(interceptorRegistry);
        order.verify(interceptorRegistry).swapInterceptors(req, targetInterceptors);
        order.verify(interceptorRegistry).swapInterceptors(req, outerInterceptors);
        assertSame(outer, MappingResult.get(req), "异步重放结束后应还原进入前的映射");
    }

    @Test
    void asyncDispatch_throwableResult_recordsEndToEndMetrics() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(req.getMethodValue()).thenReturn("GET");
        when(mappingContext.getPathRule()).thenReturn("/api/users/{id}");
        when(resp.getStatus()).thenReturn(HttpStatus.INTERNAL_SERVER_ERROR);
        Object[] args = new Object[] {};
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp)).thenReturn(args);
        when(mappingContext.invoke(args, req, resp)).thenReturn(new Object());

        // 模拟异步请求，使 doHandle 存储 start time
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.isAsyncStarted()).thenReturn(true);
        bindAsyncRequest(req, asyncWebRequest);
        when(asyncWebRequest.getConcurrentResult()).thenReturn(new RuntimeException("async error"));
        when(asyncWebRequest.hasMetricsStart()).thenReturn(true);
        when(asyncWebRequest.getMetricsStartNanos()).thenReturn(100L);

        // Step 1: doHandle → 存储 start time
        when(metrics.getNanoTime()).thenReturn(100L);
        handler.doHandle(req, resp, mappingContext);

        verify(metrics, never()).recordRequest(any(), any(), anyInt(), anyLong());

        // Step 2: asyncDispatch 抛异常 → 仍记录端到端耗时
        when(metrics.getNanoTime()).thenReturn(500L);
        handler.asyncDispatch(req, resp);

        verify(metrics).recordRequest("GET", "/api/users/{id}", 500, 400L);
    }

    // ==================== handle() — NOT found ====================

    @Test
    void handle_notFound_doesNotRecordMetrics() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        MappingResult notFound = MappingResult.notFound();
        MappingResult.set(req, notFound);
        when(mappingRegistry.mapping(req)).thenReturn(notFound);

        handler.handle(req, resp);

        verify(metrics, never()).recordRequest(any(), any(), anyInt(), anyLong());
    }

    @Test
    void invokeWithRealResult_callsPostHandleAndAfterCompletion() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        Object result = new Object();
        when(resp.isHandled()).thenReturn(true);

        handler.invokeWithRealResult(req, resp, result, null);

        verify(interceptorRegistry).postHandle(req, resp, result);
        verify(interceptorRegistry).afterCompletion(req, resp, null);
        verify(resp).flush();
    }

    @Test
    void invokeWithRealResult_withException_passesExceptionToAfterCompletion() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        Throwable exception = new RuntimeException("error");
        when(resp.isHandled()).thenReturn(true);

        handler.invokeWithRealResult(req, resp, null, exception);

        verify(interceptorRegistry).afterCompletion(req, resp, exception);
    }

    @Test
    void invokeWithRealResult_responseNotHandled_noFlush() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.isHandled()).thenReturn(false);

        handler.invokeWithRealResult(req, resp, null, null);

        verify(resp, never()).flush();
    }

    // ==================== asyncDispatch() ====================

    @Test
    void asyncDispatch_concurrentResultIsThrowable_handlesException() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        Throwable error = new RuntimeException("async error");
        bindAsyncResult(req, error);

        handler.asyncDispatch(req, resp);

        verify(exceptionRegistry).handle(error, req, resp);
    }

    @Test
    void asyncDispatch_concurrentResultIsNormal_resolvesReturnValue() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        Object concurrentResult = new Object();
        bindAsyncResult(req, concurrentResult);

        handler.asyncDispatch(req, resp);

        verify(returnValueResolverRegistry).resolveReturnValue(concurrentResult, mappingContext, req, resp);
    }

    @Test
    void asyncDispatch_alwaysCallsInvokeWithRealResult() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);

        handler.asyncDispatch(req, resp);

        verify(interceptorRegistry).postHandle(req, resp, null);
        verify(interceptorRegistry).afterCompletion(req, resp, null);
    }

    @Test
    void asyncDispatch_throwableDuringReturnValueResolution_stillInvokesRealResult() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        doThrow(new RuntimeException("resolver error")).when(returnValueResolverRegistry).resolveReturnValue(any(),
                any(), any(), any());

        Object concurrentResult = new Object();
        bindAsyncResult(req, concurrentResult);
        handler.asyncDispatch(req, resp);

        // result is set before resolveReturnValue throws, so it's the concurrentResult
        verify(interceptorRegistry).postHandle(req, resp, concurrentResult);
        // 序列化异常不再被吞掉：路由到 ExceptionRegistry，afterCompletion 携带真实异常
        verify(exceptionRegistry).handle(any(Throwable.class), eq(req), eq(resp));
        verify(interceptorRegistry).afterCompletion(eq(req), eq(resp), any(Throwable.class));
    }

    @Test
    void asyncDispatch_resetsHandledBeforeRunningAsyncFilters() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse delegate = mock(WebServerHttpResponse.class);
        // 包装器形态：复位必须走接口方法级联到真正持有标记的响应，不能靠 instanceof 判断
        WebServerHttpResponseWrapper resp = new WebServerHttpResponseWrapper(delegate);

        List<String> order = new ArrayList<>();
        doAnswer(invocation -> {
            order.add("reset");
            return null;
        }).when(delegate).resetHandled();
        doAnswer(invocation -> {
            order.add("filters");
            handler.asyncDispatchBody(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(webFilterRegistry).doAsyncFilter(eq(req), eq(resp));

        handler.asyncDispatch(req, resp);

        assertEquals(java.util.Arrays.asList("reset", "filters"), order, "异步 filter 链前必须已复位 handled");
        verify(webFilterRegistry).doAsyncFilter(eq(req), eq(resp));
    }

    @Test
    void asyncDispatch_asyncFilterThrows_afterCompletionWithoutPostHandle() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        RuntimeException error = new RuntimeException("filter boom");
        doThrow(error).when(webFilterRegistry).doAsyncFilter(eq(req), eq(resp));

        handler.asyncDispatch(req, resp);

        // filter 抛异常：handler 不在本链执行，按 Spring 语义只做 afterCompletion，不调 postHandle
        verify(exceptionRegistry).handle(error, req, resp);
        verify(interceptorRegistry).afterCompletion(req, resp, error);
        verify(interceptorRegistry, never()).postHandle(any(), any(), any());
        // 并发结果不再被写回：避免异常响应被二次覆盖
        verify(returnValueResolverRegistry, never()).resolveReturnValue(any(), any(), any(), any());
    }

    @Test
    void asyncDispatch_asyncFilterThrows_initsAndCleansUpContext() throws Exception {
        WebServerHttpRequest req = createRequest();
        MappingResult.set(req, MappingResult.notFound());
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        RuntimeException error = new RuntimeException("filter boom");
        doThrow(error).when(webFilterRegistry).doAsyncFilter(eq(req), eq(resp));

        // spy 以观察上下文初始化/清理：异步完成线程不应依赖初始请求的 ThreadLocal
        DispatcherHandler spied = spy(handler);
        when(spied.initContextHolders(any(), any())).thenReturn(true);

        spied.asyncDispatch(req, resp);

        verify(spied).initContextHolders(req, resp);
        verify(spied).removeContextHolders(req, resp);
        verify(exceptionRegistry).handle(error, req, resp);
        verify(interceptorRegistry).afterCompletion(req, resp, error);
        verify(interceptorRegistry, never()).postHandle(any(), any(), any());
    }

    @Test
    void asyncDispatch_runsAsyncFilterChainEvenOnDirectCall() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult.set(req, MappingResult.matched(mappingContext));
        Object concurrentResult = new Object();
        bindAsyncResult(req, concurrentResult);

        handler.asyncDispatch(req, resp);

        // 异步结果链走独立的 doAsyncFilter，不复用带派发类型的嵌套链
        verify(webFilterRegistry).doAsyncFilter(eq(req), eq(resp));
        verify(webFilterRegistry, never()).doFilter(any(), any(), any(DispatcherType.class));
        verify(returnValueResolverRegistry).resolveReturnValue(concurrentResult, mappingContext, req, resp);
    }

    // ==================== initContextHolders / removeContextHolders ====================

    @Test
    void initContextHolders_localeContextNotNull_returnsTrue() {
        // spring.web.locale/locale-resolver 已实现：默认 accept-header 策略恒返回 LocaleContext，
        // 故上下文初始化成功（返回 true），并写入 LocaleContextHolder。
        WebServerHttpRequest req = createRequest();
        when(req.getLocale()).thenReturn(Locale.US);
        withAcceptLanguage(req, Locale.US);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);

        boolean result = handler.initContextHolders(req, resp);

        assertTrue(result);
        assertEquals(Locale.US, LocaleContextHolder.getLocale());
        handler.removeContextHolders(req, resp);
    }

    @Test
    void removeContextHolders_resetsLocaleContext() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);

        handler.removeContextHolders(req, resp);

        assertNull(LocaleContextHolder.getLocaleContext());
    }

    @Test
    void buildLocaleContext_returnsRequestLocale() {
        // 默认 accept-header 策略：返回请求 Locale 的 LocaleContext
        WebServerHttpRequest req = createRequest();
        when(req.getLocale()).thenReturn(Locale.GERMANY);
        withAcceptLanguage(req, Locale.GERMANY);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);

        LocaleContext ctx = handler.buildLocaleContext(req, resp);

        assertNotNull(ctx);
        assertEquals(Locale.GERMANY, ctx.getLocale());
    }

    // ==================== handleWithFilter 异常路径上下文对称管理 ====================

    @Test
    void handle_filterThrows_initsAndCleansUpContext() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(mappingRegistry.mapping(req)).thenReturn(matched);
        // 无线程池：直接 EventLoop 执行，进入 handleWithFilter
        when(bizPoolRegistry.determinePool(eq(req), eq(matched))).thenReturn(null);

        RuntimeException filterEx = new RuntimeException("filter boom");
        doThrow(filterEx).when(webFilterRegistry).doFilter(any(), any());

        // spy 以观察上下文初始化/清理调用（buildLocaleContext 返回 null 时 initContextHolders=false，
        // 无法验证 removeContextHolders，故 stub initContextHolders 返回 true）
        DispatcherHandler spied = spy(handler);
        when(spied.initContextHolders(any(), any())).thenReturn(true);

        spied.handle(req, resp);

        // Filter 抛异常时，上下文应与正常路径对称：初始化 + 异常处理 + 清理
        verify(spied).initContextHolders(req, resp);
        verify(spied).removeContextHolders(req, resp);
        verify(exceptionRegistry).handle(filterEx, req, resp);
    }

    @Test
    void handle_filterThrows_doesNotInvokePostHandle() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        when(mappingRegistry.mapping(req)).thenReturn(matched);
        when(bizPoolRegistry.determinePool(eq(req), eq(matched))).thenReturn(null);
        RuntimeException filterEx = new RuntimeException("filter boom");
        doThrow(filterEx).when(webFilterRegistry).doFilter(any(), any());

        handler.handle(req, resp);

        // handler 未执行：按 Spring 语义不调 postHandle，但仍需 afterCompletion 与异常收尾
        verify(interceptorRegistry, never()).postHandle(any(), any(), any());
        verify(interceptorRegistry).afterCompletion(req, resp, filterEx);
        verify(exceptionRegistry).handle(filterEx, req, resp);
    }

    // ==================== initWithWebContext ====================

    @Test
    void initWithWebContext_setsWebContext() {
        assertNotNull(handler.getWebContext());
    }

    // ==================== handleException() ====================

    @Test
    void handleException_exceptionRegistryThrows_doesNotPropagate() {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        RuntimeException originalEx = new RuntimeException("original");
        doThrow(new RuntimeException("handler failed")).when(exceptionRegistry).handle(any(), any(), any());

        assertDoesNotThrow(() -> handler.handleException(originalEx, req, resp));
        verify(exceptionRegistry).handle(originalEx, req, resp);
    }

    // ==================== doHandle() - error paths ====================

    @Test
    void doHandle_preHandleThrowsException_caughtByExceptionRegistry() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        RuntimeException ex = new RuntimeException("preHandle error");
        when(interceptorRegistry.preHandle(req, resp)).thenThrow(ex);

        handler.doHandle(req, resp, mappingContext);

        verify(exceptionRegistry).handle(ex, req, resp);
    }

    @Test
    void doHandle_resolveReturnValueThrowsException_caughtByExceptionRegistry() throws Throwable {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        when(corsRegistry.corsHandle(req, resp)).thenReturn(false);
        when(interceptorRegistry.preHandle(req, resp)).thenReturn(true);
        when(resp.getStatus()).thenReturn(HttpStatus.OK);
        when(argumentResolverRegistry.resolveArguments(mappingContext, req, resp)).thenReturn(new Object[0]);
        Object result = new Object();
        when(mappingContext.invoke(any(), eq(req), eq(resp))).thenReturn(result);
        RuntimeException ex = new RuntimeException("return value resolver error");
        doThrow(ex).when(returnValueResolverRegistry).resolveReturnValue(any(), any(), any(), any());

        handler.doHandle(req, resp, mappingContext);

        verify(exceptionRegistry).handle(ex, req, resp);
    }

    // ==================== invokeWithRealResult() ====================

    @Test
    void invokeWithRealResult_flushFailure_stillCallsInterceptors() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        Object result = new Object();
        when(resp.isHandled()).thenReturn(true);
        doThrow(new IOException("flush failed")).when(resp).flush();

        handler.invokeWithRealResult(req, resp, result, null);

        verify(interceptorRegistry).postHandle(req, resp, result);
        verify(interceptorRegistry).afterCompletion(req, resp, null);
        verify(resp).flush();
    }

    // ==================== handleWithMappingResult() ====================

    @Test
    void handleWithMappingResult_executorOverloaded_returns503() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        ExecutorService executor = mock(ExecutorService.class);
        when(bizPoolRegistry.determinePool(req, matched)).thenReturn(executor);
        when(executor.isShutdown()).thenReturn(false);
        doThrow(new RejectedExecutionException("pool full")).when(executor).execute(any(Runnable.class));

        handler.handleWithMappingResult(req, resp, matched);

        verify(req).acquire();
        verify(req).release();
        // 负载过高：Retry-After 5秒 + 返回 503，不执行 Filter 链
        assertEquals("5", headers.getFirst("Retry-After"));
        verify(resp).sendError(HttpStatus.SERVICE_UNAVAILABLE, "Too many requests");
        verify(webFilterRegistry, never()).doFilter(any(), any());
    }

    @Test
    void handleWithMappingResult_executorShuttingDown_returns503() throws Exception {
        WebServerHttpRequest req = createRequest();
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        PathMappingContext mappingContext = mock(PathMappingContext.class);
        MappingResult matched = MappingResult.matched(mappingContext);
        MappingResult.set(req, matched);
        ExecutorService executor = mock(ExecutorService.class);
        when(bizPoolRegistry.determinePool(req, matched)).thenReturn(executor);
        doThrow(new RejectedExecutionException("pool shutdown")).when(executor).execute(any(Runnable.class));

        handler.handleWithMappingResult(req, resp, matched);

        // 关闭期同样返回 503，不在 EventLoop 上执行业务 handler 阻塞 I/O 线程
        verify(req).acquire();
        verify(req).release();
        assertEquals("5", headers.getFirst("Retry-After"));
        verify(resp).sendError(HttpStatus.SERVICE_UNAVAILABLE, "Too many requests");
        verify(webFilterRegistry, never()).doFilter(any(), any());
    }

    @Test
    void handle_multipleRequests_processEachIndependently() throws Exception {
        WebServerHttpRequest req1 = createRequest();
        WebServerHttpRequest req2 = createRequest();
        WebServerHttpResponse resp1 = mock(WebServerHttpResponse.class);
        when(resp1.getStatus()).thenReturn(HttpStatus.OK);
        WebServerHttpResponse resp2 = mock(WebServerHttpResponse.class);
        when(resp2.getStatus()).thenReturn(HttpStatus.OK);
        PathMappingContext ctx1 = mock(PathMappingContext.class);
        PathMappingContext ctx2 = mock(PathMappingContext.class);
        MappingResult matched1 = MappingResult.matched(ctx1);
        MappingResult matched2 = MappingResult.matched(ctx2);
        MappingResult.set(req1, matched1);
        MappingResult.set(req2, matched2);
        when(mappingRegistry.mapping(req1)).thenReturn(matched1);
        when(mappingRegistry.mapping(req2)).thenReturn(matched2);
        when(corsRegistry.corsHandle(any(), any())).thenReturn(false);
        when(interceptorRegistry.preHandle(any(), any())).thenReturn(true);
        when(argumentResolverRegistry.resolveArguments(any(), any(), any())).thenReturn(new Object[0]);

        handler.handle(req1, resp1);
        handler.handle(req2, resp2);

        verify(mappingRegistry).mapping(req1);
        verify(mappingRegistry).mapping(req2);
    }

    /**
     * 让 mock 请求真的带上 {@code Accept-Language}：accept-header 策略只采信“带头”的请求， 无头时按配置的 {@code spring.web.locale} 回退，仍无配置才落到
     * JVM 默认。
     */
    private static void withAcceptLanguage(WebServerHttpRequest req, Locale locale) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ACCEPT_LANGUAGE, locale.toLanguageTag());
        when(req.getHeaders()).thenReturn(headers);
    }

}
