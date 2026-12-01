package io.springperf.web.support.servlet;

import io.springperf.web.core.async.PerfAsyncWebRequest;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PerfAsyncContextTest {

    @Mock
    PerfAsyncWebRequest asyncWebRequest;
    @Mock
    WebServerHttpRequest webRequest;
    @Mock
    WebServerHttpResponse webResponse;
    @Mock
    jakarta.servlet.ServletRequest servletRequest;
    @Mock
    jakarta.servlet.ServletResponse servletResponse;
    @Mock
    RequestContext requestContext;

    private PerfAsyncContext asyncContext;

    @BeforeEach
    void setUp() {
        lenient().when(webRequest.getRequestContext()).thenReturn(requestContext);
        asyncContext = new PerfAsyncContext(asyncWebRequest, webRequest, webResponse, servletRequest, servletResponse,
                true);
    }

    @Test
    void getRequest_returnsServletRequest() {
        assertSame(servletRequest, asyncContext.getRequest());
    }

    @Test
    void getResponse_returnsServletResponse() {
        assertSame(servletResponse, asyncContext.getResponse());
    }

    @Test
    void hasOriginalRequestAndResponse_returnsTrue() {
        assertTrue(asyncContext.hasOriginalRequestAndResponse());
    }

    @Test
    void hasOriginalRequestAndResponse_falseWhenWrappedRequestUsed() {
        // 规范：仅当 startAsync 传入的就是原始 request/response 时为 true
        PerfAsyncContext wrapped = new PerfAsyncContext(asyncWebRequest, webRequest, webResponse,
                mock(jakarta.servlet.ServletRequest.class), servletResponse, false);
        assertFalse(wrapped.hasOriginalRequestAndResponse());
    }

    @Test
    void complete_marksCycleCompleted() {
        assertFalse(asyncContext.isCompleted());
        asyncContext.complete();
        assertTrue(asyncContext.isCompleted());
    }

    @Test
    void dispatch_marksCycleCompleted() {
        // 规范：isAsyncStarted 在异步已 dispatch/complete 后必须为 false
        asyncContext.dispatch();
        assertTrue(asyncContext.isCompleted());
    }

    @Test
    void complete_twice_firesOnCompleteOnlyOnce() throws Exception {
        AsyncListener listener = mock(AsyncListener.class);
        asyncContext.addListener(listener);
        asyncContext.complete();
        asyncContext.complete();
        verify(listener, times(1)).onComplete(any(AsyncEvent.class));
    }

    @Test
    void addListener_overload_eventCarriesRegisteredRequestAndResponse() throws Exception {
        AsyncListener listener = mock(AsyncListener.class);
        jakarta.servlet.ServletRequest wrappedRequest = mock(jakarta.servlet.ServletRequest.class);
        jakarta.servlet.ServletResponse wrappedResponse = mock(jakarta.servlet.ServletResponse.class);
        asyncContext.addListener(listener, wrappedRequest, wrappedResponse);

        asyncContext.complete();

        org.mockito.ArgumentCaptor<AsyncEvent> captor = org.mockito.ArgumentCaptor.forClass(AsyncEvent.class);
        verify(listener).onComplete(captor.capture());
        assertSame(wrappedRequest, captor.getValue().getSuppliedRequest());
        assertSame(wrappedResponse, captor.getValue().getSuppliedResponse());
    }

    @Test
    void dispatch_withPath_dispatcherTypeIsAsyncDuringForward() {
        PerfHttpServletRequest perfRequest = mock(PerfHttpServletRequest.class);
        when(perfRequest.getDispatcherType()).thenReturn(jakarta.servlet.DispatcherType.REQUEST);
        PerfAsyncContext context = new PerfAsyncContext(asyncWebRequest, webRequest, webResponse, perfRequest,
                servletResponse, true);
        io.springperf.web.support.SupportDispatcherHandler supportHandler = mock(
                io.springperf.web.support.SupportDispatcherHandler.class);
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(supportHandler);
        doAnswer(invocation -> {
            verify(perfRequest).setDispatcherType(jakarta.servlet.DispatcherType.ASYNC);
            return null;
        }).when(supportHandler).forward(webRequest, webResponse, "/async-target",
                io.springperf.web.core.filter.DispatcherType.ASYNC);

        context.dispatch("/async-target");

        verify(supportHandler).forward(webRequest, webResponse, "/async-target",
                io.springperf.web.core.filter.DispatcherType.ASYNC);
        var inOrder = inOrder(perfRequest);
        inOrder.verify(perfRequest).setDispatcherType(jakarta.servlet.DispatcherType.ASYNC);
        // 分派结束后恢复原值，避免影响同一请求后续代码
        inOrder.verify(perfRequest).setDispatcherType(jakarta.servlet.DispatcherType.REQUEST);
    }

    @Test
    void dispatch_withPath_resetsHandledBeforeTargetHandlerWritesResponse() {
        io.springperf.web.http.BaseWebServerHttpResponse baseResponse = mock(
                io.springperf.web.http.BaseWebServerHttpResponse.class);
        PerfAsyncContext context = new PerfAsyncContext(asyncWebRequest, webRequest, baseResponse, servletRequest,
                servletResponse, true);
        io.springperf.web.support.SupportDispatcherHandler supportHandler = mock(
                io.springperf.web.support.SupportDispatcherHandler.class);
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(supportHandler);

        context.dispatch("/async-target");

        var inOrder = inOrder(baseResponse, supportHandler);
        inOrder.verify(baseResponse).resetHandled();
        inOrder.verify(supportHandler).forward(webRequest, baseResponse, "/async-target",
                io.springperf.web.core.filter.DispatcherType.ASYNC);
    }

    @Test
    void dispatch_withPath_wrappedRequest_setsDispatcherTypeOnUnderlyingPerfRequest() {
        PerfHttpServletRequest perfRequest = mock(PerfHttpServletRequest.class);
        java.util.concurrent.atomic.AtomicReference<jakarta.servlet.DispatcherType> current = new java.util.concurrent.atomic.AtomicReference<>(
                jakarta.servlet.DispatcherType.REQUEST);
        when(perfRequest.getDispatcherType()).thenAnswer(inv -> current.get());
        doAnswer(inv -> {
            current.set(inv.getArgument(0));
            return null;
        }).when(perfRequest).setDispatcherType(any());
        jakarta.servlet.http.HttpServletRequestWrapper wrapped = new jakarta.servlet.http.HttpServletRequestWrapper(
                perfRequest);
        PerfAsyncContext context = new PerfAsyncContext(asyncWebRequest, webRequest, webResponse, wrapped,
                servletResponse, true);
        io.springperf.web.support.SupportDispatcherHandler supportHandler = mock(
                io.springperf.web.support.SupportDispatcherHandler.class);
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(supportHandler);
        doAnswer(invocation -> {
            assertEquals(jakarta.servlet.DispatcherType.ASYNC, perfRequest.getDispatcherType(),
                    "Filter 包装后目标 handler 看到的派发类型必须是 ASYNC");
            return null;
        }).when(supportHandler).forward(webRequest, webResponse, "/async-target",
                io.springperf.web.core.filter.DispatcherType.ASYNC);

        context.dispatch("/async-target");

        verify(perfRequest).setDispatcherType(jakarta.servlet.DispatcherType.ASYNC);
        verify(perfRequest).setDispatcherType(jakarta.servlet.DispatcherType.REQUEST);
    }

    @Test
    void dispatch_withPath_advancesFrameworkAsyncState() {
        io.springperf.web.support.SupportDispatcherHandler supportHandler = mock(
                io.springperf.web.support.SupportDispatcherHandler.class);
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(supportHandler);

        asyncContext.dispatch("/async-target");

        // Servlet 原生 ASYNC 再派发只收尾框架状态，不得触发 Callable/DeferredResult 的异步结果链
        verify(asyncWebRequest).completeServletDispatch();
        verify(asyncWebRequest, never()).dispatch();
        assertTrue(asyncContext.isCompleted(), "dispatch 后异步周期即结束，目标 handler 里 isAsyncStarted() 应为 false");
    }

    @Test
    void dispatch_withPath_forwardThrows_stillEndsAsyncCycle() {
        io.springperf.web.support.SupportDispatcherHandler supportHandler = mock(
                io.springperf.web.support.SupportDispatcherHandler.class);
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(supportHandler);
        doThrow(new RuntimeException("boom")).when(supportHandler).forward(any(), any(), anyString(),
                any(io.springperf.web.core.filter.DispatcherType.class));

        assertThrows(RuntimeException.class, () -> asyncContext.dispatch("/async-target"));

        assertTrue(asyncContext.isCompleted(), "异常路径也必须结束异步周期，避免 isAsyncStarted() 永真");
    }

    @Test
    void dispatch_delegatesToAsyncWebRequest() {
        asyncContext.dispatch();
        verify(asyncWebRequest).dispatch();
    }

    @Test
    void complete_delegatesToAsyncWebRequest() {
        asyncContext.complete();
        verify(asyncWebRequest).complete();
    }

    @Test
    void setTimeout_setsTimeout() {
        asyncContext.setTimeout(5000L);
        assertEquals(5000L, asyncContext.getTimeout());
        verify(asyncWebRequest).setTimeout(5000L);
    }

    @Test
    void addListener_firesOnComplete() throws Exception {
        AsyncListener listener = mock(AsyncListener.class);
        asyncContext.addListener(listener);
        asyncContext.complete();
        verify(listener).onComplete(any(AsyncEvent.class));
    }

    @Test
    void constructor_doesNotRegisterHandlers() {
        verify(asyncWebRequest, never()).addTimeoutHandler(any());
        verify(asyncWebRequest, never()).addErrorHandler(any());
    }

    @Test
    void addListener_registersHandlersLazily() throws Exception {
        AsyncListener listener = mock(AsyncListener.class);
        asyncContext.addListener(listener);
        verify(asyncWebRequest).addTimeoutHandler(any(Runnable.class));
        verify(asyncWebRequest).addErrorHandler(any());
    }

    @Test
    void timeoutHandler_firesOnTimeoutOnListeners() throws Exception {
        AsyncListener listener = mock(AsyncListener.class);
        asyncContext.addListener(listener);
        org.mockito.ArgumentCaptor<Runnable> captor = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(asyncWebRequest).addTimeoutHandler(captor.capture());
        captor.getValue().run();
        verify(listener).onTimeout(any(AsyncEvent.class));
    }

    @Test
    void errorHandler_firesOnErrorOnListeners() throws Exception {
        AsyncListener listener = mock(AsyncListener.class);
        asyncContext.addListener(listener);
        org.mockito.ArgumentCaptor<java.util.function.Consumer> captor = org.mockito.ArgumentCaptor
                .forClass(java.util.function.Consumer.class);
        verify(asyncWebRequest).addErrorHandler(captor.capture());
        captor.getValue().accept(new RuntimeException("test"));
        verify(listener).onError(any(AsyncEvent.class));
    }

    @Test
    void createListener_createsInstance() {
        AsyncListener listener = asyncContext.createListener(TestAsyncListener.class);
        assertNotNull(listener);
        assertInstanceOf(TestAsyncListener.class, listener);
    }

    @Test
    void start_executesTask() throws Exception {
        Runnable task = mock(Runnable.class);
        asyncContext.start(task);
        // timeout verify 已覆盖异步执行轮询，无需额外 Thread.sleep
        verify(task, timeout(1000)).run();
    }

    public static class TestAsyncListener implements AsyncListener {
        @Override
        public void onStartAsync(AsyncEvent event) {
        }

        @Override
        public void onComplete(AsyncEvent event) {
        }

        @Override
        public void onTimeout(AsyncEvent event) {
        }

        @Override
        public void onError(AsyncEvent event) {
        }
    }

    /* ==================== 补充覆盖 ==================== */

    @Test
    void dispatch_withPath_supportDispatcher_forwards() {
        io.springperf.web.support.SupportDispatcherHandler supportHandler = mock(
                io.springperf.web.support.SupportDispatcherHandler.class);
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(supportHandler);

        asyncContext.dispatch("/forward-target");

        verify(supportHandler).forward(webRequest, webResponse, "/forward-target",
                io.springperf.web.core.filter.DispatcherType.ASYNC);
    }

    @Test
    void dispatch_withPath_plainDispatcher_fallsBackToAsyncDispatch() {
        io.springperf.web.core.DispatcherHandler plain = mock(io.springperf.web.core.DispatcherHandler.class);
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(plain);

        asyncContext.dispatch("/somewhere");

        verify(asyncWebRequest).dispatch();
        verify(asyncWebRequest, never()).complete();
    }

    @Test
    void dispatch_servletContextPath_delegatesToPathDispatch() {
        io.springperf.web.context.WebContext webContext = mock(io.springperf.web.context.WebContext.class);
        when(webRequest.getWebContext()).thenReturn(webContext);
        when(webContext.getDispatcherHandler()).thenReturn(mock(io.springperf.web.core.DispatcherHandler.class));

        asyncContext.dispatch(mock(jakarta.servlet.ServletContext.class), "/x");

        verify(asyncWebRequest).dispatch();
    }

    @Test
    void addListener_overload_registersHandlers() {
        AsyncListener listener = mock(AsyncListener.class);
        asyncContext.addListener(listener, servletRequest, servletResponse);
        verify(asyncWebRequest).addTimeoutHandler(any(Runnable.class));
        verify(asyncWebRequest).addErrorHandler(any());
    }

    static class NoDefaultCtorListener implements AsyncListener {
        @SuppressWarnings("unused")
        NoDefaultCtorListener(String required) {
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
        }

        @Override
        public void onComplete(AsyncEvent event) {
        }

        @Override
        public void onTimeout(AsyncEvent event) {
        }

        @Override
        public void onError(AsyncEvent event) {
        }
    }

    @Test
    void createListener_noDefaultConstructor_throwsIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> asyncContext.createListener(NoDefaultCtorListener.class));
    }

    @Test
    void listener_onCompleteThrows_swallowedAndContinues() throws Exception {
        AsyncListener throwing = mock(AsyncListener.class);
        doThrow(new RuntimeException("listener boom")).when(throwing).onComplete(any(AsyncEvent.class));
        AsyncListener ok = mock(AsyncListener.class);
        asyncContext.addListener(throwing);
        asyncContext.addListener(ok);

        assertDoesNotThrow(() -> asyncContext.complete());

        verify(ok).onComplete(any(AsyncEvent.class));
    }
}
