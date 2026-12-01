package io.springperf.web.support.servlet.filter;

import io.springperf.web.core.filter.FilterChain;
import io.springperf.web.core.filter.WebFilter;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.PerfHttpServletRequest;
import io.springperf.web.support.servlet.PerfHttpServletResponse;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FilterWrapperTest {

    @Mock
    Filter servletFilter;

    @Mock
    WebServerHttpRequest request;

    @Mock
    WebServerHttpResponse response;

    @Mock
    FilterChain chain;

    @Mock
    RequestContext requestContext;

    @Test
    void constructor_filterOnly_defaultOrder() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);

        assertEquals(WebFilter.defaultOrder, wrapper.getOrder());
    }

    @Test
    void doFilter_callsDoFilterInternal() throws Exception {
        when(request.getRequestContext()).thenReturn(requestContext);

        FilterWrapper wrapper = new FilterWrapper(servletFilter);
        wrapper.doFilter(request, response, chain);

        // 桥接层的唯一职责就是参数适配：any() 放开等于什么都没验证。
        ArgumentCaptor<jakarta.servlet.ServletRequest> reqCap = ArgumentCaptor
                .forClass(jakarta.servlet.ServletRequest.class);
        ArgumentCaptor<jakarta.servlet.ServletResponse> respCap = ArgumentCaptor
                .forClass(jakarta.servlet.ServletResponse.class);
        ArgumentCaptor<jakarta.servlet.FilterChain> chainCap = ArgumentCaptor
                .forClass(jakarta.servlet.FilterChain.class);
        verify(servletFilter).doFilter(reqCap.capture(), respCap.capture(), chainCap.capture());
        assertInstanceOf(PerfHttpServletRequest.class, reqCap.getValue(), "必须传入 servlet 请求包装，而非框架原始请求");
        assertInstanceOf(PerfHttpServletResponse.class, respCap.getValue(), "必须传入 servlet 响应包装");
        assertInstanceOf(PerfHttpServletFilterChain.class, chainCap.getValue(), "必须传入适配后的 FilterChain");
    }

    @Test
    void doFilterInternal_createsServletAdapterContextLazily() throws Exception {
        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(ServletAttribute.getAttributeKey())).thenReturn(null);

        FilterWrapper wrapper = spy(new FilterWrapper(servletFilter));
        wrapper.doFilter(request, response, chain);

        verify(requestContext).setAttribute(eq(ServletAttribute.getAttributeKey()), any());
        verify(servletFilter).doFilter(any(jakarta.servlet.ServletRequest.class),
                any(jakarta.servlet.ServletResponse.class), any(jakarta.servlet.FilterChain.class));
    }

    @Test
    void doFilterInternal_reusesExistingServletAdapterContext() throws Exception {
        PerfHttpServletRequest restRequest = mock(PerfHttpServletRequest.class);
        PerfHttpServletResponse restResponse = mock(PerfHttpServletResponse.class);
        // 同一派发：适配链就是为当前链建的，必须复用（同一次 REQUEST 链上 N 个 filter 不该 N 次重建）
        jakarta.servlet.FilterChain servletFilterChain = new PerfHttpServletFilterChain(request, response, chain);

        ServletAdapterContext existingCtx = mock(ServletAdapterContext.class);
        when(existingCtx.getRequest()).thenReturn(restRequest);
        when(existingCtx.getResponse()).thenReturn(restResponse);
        when(existingCtx.getFilterChain()).thenReturn(servletFilterChain);

        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(ServletAttribute.getAttributeKey())).thenReturn(existingCtx);

        FilterWrapper wrapper = spy(new FilterWrapper(servletFilter));
        wrapper.doFilter(request, response, chain);

        verify(servletFilter).doFilter(restRequest, restResponse, servletFilterChain);
        verify(existingCtx, never()).setFilterChain(any());
        // WebFilter 包装请求后必须回设委托，否则参数解析仍读旧 request
        verify(existingCtx).rebindFrameworkRequest(request);
        verify(existingCtx).rebindFrameworkResponse(response);
    }

    @Test
    void doFilterInternal_nestedDispatch_replacesChainOfOuterDispatch() throws Exception {
        // 回归：嵌套派发（FORWARD/INCLUDE/ASYNC）与外层 REQUEST 链是不同对象。复用外层适配链会让
        // filter 的 chain.doFilter 把外层链继续往下推 —— 跳过嵌套链剩余 filter，ASYNC 重放则会
        // 二次调用 handler 触发 "Async already started"（客户端读到超时）。
        FilterChain innerChain = mock(FilterChain.class);
        jakarta.servlet.FilterChain outerAdapter = new PerfHttpServletFilterChain(request, response, chain);

        ServletAdapterContext existingCtx = mock(ServletAdapterContext.class);
        when(existingCtx.getRequest()).thenReturn(mock(PerfHttpServletRequest.class));
        when(existingCtx.getResponse()).thenReturn(mock(PerfHttpServletResponse.class));
        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(ServletAttribute.getAttributeKey())).thenReturn(existingCtx);
        jakarta.servlet.FilterChain[] current = { outerAdapter };
        when(existingCtx.getFilterChain()).thenAnswer(inv -> current[0]);
        doAnswer(inv -> {
            current[0] = inv.getArgument(0);
            return null;
        }).when(existingCtx).setFilterChain(any());

        new FilterWrapper(servletFilter).doFilter(request, response, innerChain);

        ArgumentCaptor<jakarta.servlet.FilterChain> chainCap = ArgumentCaptor
                .forClass(jakarta.servlet.FilterChain.class);
        verify(servletFilter).doFilter(any(), any(), chainCap.capture());
        PerfHttpServletFilterChain passed = assertInstanceOf(PerfHttpServletFilterChain.class, chainCap.getValue());
        assertTrue(passed.isFor(innerChain), "必须换成代理当前派发链的适配链，而不是继续用外层 REQUEST 链");
        assertFalse(passed.isFor(chain), "不得复用外层派发的适配链");
    }

    @Test
    void doFilterInternal_whenAdapterHasNoFilterChain_setsOne() throws Exception {
        ServletAdapterContext existingCtx = mock(ServletAdapterContext.class);
        when(existingCtx.getRequest()).thenReturn(mock(PerfHttpServletRequest.class));
        when(existingCtx.getResponse()).thenReturn(mock(PerfHttpServletResponse.class));
        // 让 mock 的 setFilterChain 真正生效，才能验证第二次 getFilterChain() 拿到新建的链
        jakarta.servlet.FilterChain[] current = new jakarta.servlet.FilterChain[1];
        when(existingCtx.getFilterChain()).thenAnswer(inv -> current[0]);
        doAnswer(inv -> {
            current[0] = inv.getArgument(0);
            return null;
        }).when(existingCtx).setFilterChain(any());
        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(ServletAttribute.getAttributeKey())).thenReturn(existingCtx);

        new FilterWrapper(servletFilter).doFilter(request, response, chain);

        verify(existingCtx).setFilterChain(isA(PerfHttpServletFilterChain.class));
        // 复用 ctx 但缺 filterChain 时必须补齐后再传给 servlet filter
        verify(servletFilter).doFilter(any(), any(), isA(PerfHttpServletFilterChain.class));
    }

    @Test
    void doFilter_servletFilterThrows_shortCircuitsChain() throws Exception {
        when(request.getRequestContext()).thenReturn(requestContext);
        jakarta.servlet.ServletException failure = new jakarta.servlet.ServletException("boom");
        doThrow(failure).when(servletFilter).doFilter(any(), any(), any());

        FilterWrapper wrapper = new FilterWrapper(servletFilter);

        assertSame(failure,
                assertThrows(jakarta.servlet.ServletException.class, () -> wrapper.doFilter(request, response, chain)),
                "servlet filter 异常应原样传播");
        // servlet filter 抛异常时必须短路，不得继续放行框架链
        verify(chain, never()).doFilter(any(WebServerHttpRequest.class), any(WebServerHttpResponse.class));
    }

    @Test
    void getComponentName_containsClassNameAndInstanceIdentity() {
        // 回归 P2 正确性组 C4：同类不同实例不得被按类名去重误杀；
        // 同一实例重复包装时 identityHashCode 相同，名字相同（仍去重）。
        Filter servletFilter = new TestFilter();
        FilterWrapper wrapper = new FilterWrapper(servletFilter);

        String name = wrapper.getComponentName();
        assertTrue(name.startsWith("io.springperf.web.support.servlet.filter.FilterWrapperTest$TestFilter@"));
        assertEquals(name, new FilterWrapper(servletFilter).getComponentName());
    }

    @Test
    void getComponentName_differentInstances_distinct() {
        FilterWrapper w1 = new FilterWrapper(new TestFilter());
        FilterWrapper w2 = new FilterWrapper(new TestFilter());

        assertNotEquals(w1.getComponentName(), w2.getComponentName(),
                "不同 filter 实例必须持有不同 componentName，否则低 order 者被静默销毁");
    }

    @Test
    void toString_returnsFilterToString() {
        when(servletFilter.toString()).thenReturn("MyFilter@123");

        FilterWrapper wrapper = new FilterWrapper(servletFilter);

        assertEquals("MyFilter@123", wrapper.toString());
    }

    @Test
    void createServletAdapterContext_createsValidContext() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);

        ServletAdapterContext ctx = wrapper.createServletAdapterContext(request, response, chain);

        assertNotNull(ctx);
        assertInstanceOf(PerfHttpServletRequest.class, ctx.getRequest());
        assertInstanceOf(PerfHttpServletResponse.class, ctx.getResponse());
        assertInstanceOf(PerfHttpServletFilterChain.class, ctx.getFilterChain());
        assertSame(ctx.getPerfRequest(), ctx.getRequest(), "新建时 request 应就是 perfRequest");
        assertSame(ctx.getPerfResponse(), ctx.getResponse(), "新建时 response 应就是 perfResponse");
    }

    @Test
    void dispatchSwitches_defaultOnlyRequestAndAsyncResult() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);

        assertTrue(wrapper.runOnRequestDispatch(), "Servlet Filter 默认参与 REQUEST");
        assertFalse(wrapper.runOnForwardDispatch());
        assertFalse(wrapper.runOnIncludeDispatch());
        assertTrue(wrapper.runOnAsyncResultDispatch(), "Servlet Filter 默认参与框架异步结果链");
        assertFalse(wrapper.runOnServletAsyncDispatch(), "未声明 ASYNC 时不得参与 Servlet ASYNC 派发");
    }

    @Test
    void dispatchSwitches_declaredTypesDriveServletDispatch() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);
        wrapper.setDispatcherTypes(java.util.Set.of(io.springperf.web.core.filter.DispatcherType.REQUEST,
                io.springperf.web.core.filter.DispatcherType.ASYNC));

        assertTrue(wrapper.runOnRequestDispatch());
        assertTrue(wrapper.runOnServletAsyncDispatch());
        assertTrue(wrapper.runOnAsyncResultDispatch(), "异步结果链与声明的 dispatcherTypes 无关");
    }

    @Test
    void dispatchSwitches_forwardIncludeOnly() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);
        wrapper.setDispatcherTypes(java.util.Set.of(io.springperf.web.core.filter.DispatcherType.FORWARD,
                io.springperf.web.core.filter.DispatcherType.INCLUDE));

        assertFalse(wrapper.runOnRequestDispatch(), "未声明 REQUEST 时不得参与 REQUEST");
        assertTrue(wrapper.runOnForwardDispatch());
        assertTrue(wrapper.runOnIncludeDispatch());
        assertFalse(wrapper.runOnServletAsyncDispatch());
        assertTrue(wrapper.runOnAsyncResultDispatch(), "异步结果链与声明的 dispatcherTypes 无关");
    }

    @Test
    void dispatchSwitches_emptyTypes_disablesEveryDispatchIncludingAsyncResult() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);
        wrapper.setDispatcherTypes(java.util.Collections.emptySet());

        assertFalse(wrapper.runOnRequestDispatch());
        assertFalse(wrapper.runOnForwardDispatch());
        assertFalse(wrapper.runOnIncludeDispatch());
        assertFalse(wrapper.runOnServletAsyncDispatch());
        assertFalse(wrapper.runOnAsyncResultDispatch(), "只声明 ERROR（写入空集）时任何派发都不执行");
    }

    @Test
    void dispatchSwitches_asyncResultDisabled_skipsAsyncResultChainOnly() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);
        wrapper.setAsyncResultDispatchEnabled(false);

        assertTrue(wrapper.runOnRequestDispatch());
        assertFalse(wrapper.runOnAsyncResultDispatch());
        assertFalse(wrapper.runOnServletAsyncDispatch(), "默认仍只声明 REQUEST");
    }

    @Test
    void dispatchSwitches_servletAsyncDisabled_keepsAsyncResultChain() {
        FilterWrapper wrapper = new FilterWrapper(servletFilter);
        wrapper.setDispatcherTypes(java.util.Set.of(io.springperf.web.core.filter.DispatcherType.ASYNC));
        wrapper.setServletAsyncDispatchEnabled(false);

        assertFalse(wrapper.runOnRequestDispatch());
        assertFalse(wrapper.runOnServletAsyncDispatch());
        assertTrue(wrapper.runOnAsyncResultDispatch(), "Servlet ASYNC 开关不应影响框架异步结果链");
    }

    static class TestFilter implements Filter {
        @Override
        public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response,
                jakarta.servlet.FilterChain chain) {
        }

        @Override
        public void init(jakarta.servlet.FilterConfig filterConfig) {
        }

        @Override
        public void destroy() {
        }
    }
}
