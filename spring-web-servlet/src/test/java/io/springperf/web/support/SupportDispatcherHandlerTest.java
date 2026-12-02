package io.springperf.web.support;

import io.springperf.web.core.filter.DispatcherType;
import io.springperf.web.core.filter.WebFilterRegistry;
import io.springperf.web.core.interceptor.HandlerInterceptor;
import io.springperf.web.core.interceptor.InterceptorRegistry;
import io.springperf.web.core.mapping.MappingRegistry;
import io.springperf.web.core.mapping.MappingResult;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.PerfHttpServletRequest;
import io.springperf.web.support.servlet.PerfHttpServletResponse;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SupportDispatcherHandlerTest {

    @Mock
    WebServerHttpRequest req;

    @Mock
    WebServerHttpResponse resp;

    @Mock
    RequestContext requestContext;

    @Mock
    ServletAdapterContext adapterContext;

    @Mock
    PerfHttpServletRequest restRequest;

    @Mock
    PerfHttpServletResponse restResponse;

    @AfterEach
    void cleanUp() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void getComponentName_returnsDispatcherHandler() {
        SupportDispatcherHandler handler = new SupportDispatcherHandler();

        assertEquals("DispatcherHandler", handler.getComponentName());
    }

    @Test
    void buildRequestAttributes_withAdapterContext_usesExistingServletWrappers() {
        when(req.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(ServletAttribute.getAttributeKey())).thenReturn(adapterContext);
        when(adapterContext.getRequest()).thenReturn(restRequest);
        when(adapterContext.getResponse()).thenReturn(restResponse);

        SupportDispatcherHandler handler = new SupportDispatcherHandler();
        ServletRequestAttributes attrs = handler.buildRequestAttributes(req, resp);

        assertNotNull(attrs);
        assertSame(restRequest, attrs.getRequest());
        assertSame(restResponse, attrs.getResponse());
    }

    @Test
    void buildRequestAttributes_withoutAdapterContext_createsNewServletWrappers() {
        when(req.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(ServletAttribute.getAttributeKey())).thenReturn(null);

        SupportDispatcherHandler handler = new SupportDispatcherHandler();
        ServletRequestAttributes attrs = handler.buildRequestAttributes(req, resp);

        assertNotNull(attrs);
        assertNotNull(attrs.getRequest());
        assertNotNull(attrs.getResponse());
    }

    @Test
    void buildRequestAttributes_withNullRequestContext_throwsNpe() {
        when(req.getRequestContext()).thenReturn(null);

        SupportDispatcherHandler handler = new SupportDispatcherHandler();
        assertThrows(NullPointerException.class, () -> handler.buildRequestAttributes(req, resp));
    }

    @Test
    void removeContextHolders_resetsRequestContextHolder() {
        ServletRequestAttributes attributes = org.mockito.Mockito.mock(ServletRequestAttributes.class);
        RequestContextHolder.setRequestAttributes(attributes);
        assertSame(attributes, RequestContextHolder.getRequestAttributes(), "前置条件：holder 已持有属性");

        SupportDispatcherHandler handler = new SupportDispatcherHandler();
        handler.removeContextHolders(req, resp);

        assertNull(RequestContextHolder.getRequestAttributes(), "removeContextHolders 必须清空 holder");
    }

    /** 用真实属性表模拟 request context，让「内层清空 + 外层恢复」可被真实断言。 */
    private Map<Object, Object> bindFastAttributes() {
        Map<Object, Object> attrs = new HashMap<>();
        when(req.getRequestContext()).thenReturn(requestContext);
        when(req.getURI()).thenReturn(java.net.URI.create("/original?a=1"));
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());
        return attrs;
    }

    private SupportDispatcherHandler handlerWithRegistries(MappingRegistry mappingRegistry,
            WebFilterRegistry webFilterRegistry) {
        SupportDispatcherHandler handler = new SupportDispatcherHandler();
        org.springframework.test.util.ReflectionTestUtils.setField(handler, "mappingRegistry", mappingRegistry);
        org.springframework.test.util.ReflectionTestUtils.setField(handler, "webFilterRegistry", webFilterRegistry);
        // 真实 InterceptorRegistry：缓存换入/换出是它的职责，用 mock 只能证明「调过方法」
        org.springframework.test.util.ReflectionTestUtils.setField(handler, "interceptorRegistry",
                new InterceptorRegistry());
        return handler;
    }

    @Test
    void forward_innerDispatch_resolvesInterceptorsForTargetAndRestoresOuter() throws Exception {
        Map<Object, Object> attrs = bindFastAttributes();
        MappingRegistry mappingRegistry = mock(MappingRegistry.class);
        when(mappingRegistry.mapping(any())).thenReturn(MappingResult.matched(mock(PathMappingContext.class)));
        WebFilterRegistry webFilterRegistry = mock(WebFilterRegistry.class);
        List<HandlerInterceptor> outerInterceptors = new ArrayList<>();
        attrs.put(InterceptorRegistry.INTERCEPTORS_ATTRIBUTE, outerInterceptors);

        List<Object> seenDuringInner = new ArrayList<>();
        doAnswer(inv -> {
            seenDuringInner.add(requestContext.getAttribute(InterceptorRegistry.INTERCEPTORS_ATTRIBUTE));
            return null;
        }).when(webFilterRegistry).doFilter(any(), any(), eq(DispatcherType.FORWARD));

        handlerWithRegistries(mappingRegistry, webFilterRegistry).forward(req, resp, "/target", DispatcherType.FORWARD);

        assertEquals(1, seenDuringInner.size());
        assertNull(seenDuringInner.get(0), "内层派发开始时拦截器缓存必须清空，才能按目标 mapping 重新解析");
        assertSame(outerInterceptors, attrs.get(InterceptorRegistry.INTERCEPTORS_ATTRIBUTE),
                "返回后必须恢复外层拦截器列表，供外层 postHandle/afterCompletion 使用");
    }

    @Test
    void include_innerDispatch_resolvesInterceptorsForTargetAndRestoresOuter() throws Exception {
        Map<Object, Object> attrs = bindFastAttributes();
        MappingRegistry mappingRegistry = mock(MappingRegistry.class);
        when(mappingRegistry.mapping(any())).thenReturn(MappingResult.matched(mock(PathMappingContext.class)));
        WebFilterRegistry webFilterRegistry = mock(WebFilterRegistry.class);
        List<HandlerInterceptor> outerInterceptors = new ArrayList<>();
        attrs.put(InterceptorRegistry.INTERCEPTORS_ATTRIBUTE, outerInterceptors);

        List<Object> seenDuringInner = new ArrayList<>();
        doAnswer(inv -> {
            seenDuringInner.add(requestContext.getAttribute(InterceptorRegistry.INTERCEPTORS_ATTRIBUTE));
            return null;
        }).when(webFilterRegistry).doFilter(any(), any(), eq(DispatcherType.INCLUDE));

        handlerWithRegistries(mappingRegistry, webFilterRegistry).include(req, resp, "/target", DispatcherType.INCLUDE);

        assertEquals(1, seenDuringInner.size());
        assertNull(seenDuringInner.get(0), "内联派发开始时拦截器缓存必须清空");
        assertSame(outerInterceptors, attrs.get(InterceptorRegistry.INTERCEPTORS_ATTRIBUTE), "返回后必须恢复外层拦截器列表");
    }
}
