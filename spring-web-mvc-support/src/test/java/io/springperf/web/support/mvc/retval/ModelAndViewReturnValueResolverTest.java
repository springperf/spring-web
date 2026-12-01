package io.springperf.web.support.mvc.retval;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.mapping.MappingHandlerMethod;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.core.view.ForwardDispatcher;
import io.springperf.web.view.View;
import io.springperf.web.view.ViewResolverRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.ModelAndView;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ModelAndViewReturnValueResolverTest {

    @Mock
    WebContext webContext;
    @Mock
    ViewResolverRegistry viewResolverRegistry;
    @Mock
    WebServerHttpRequest req;
    @Mock
    WebServerHttpResponse resp;
    @Mock
    RequestContext requestContext;
    @Mock
    MappingHandlerMethod mappingContext;

    private ModelAndViewReturnValueResolver resolver;

    @BeforeEach
    void setUp() {
        lenient().when(webContext.getWebComponentWithDefault(eq(ViewResolverRegistry.class), any()))
                .thenReturn(viewResolverRegistry);
        resolver = new ModelAndViewReturnValueResolver();
        resolver.initWithWebContext(webContext);
    }

    private MethodParameter mavParam() throws Exception {
        return new MethodParameter(getClass().getMethod("dummyMav"), -1);
    }

    @SuppressWarnings("unused")
    public ModelAndView dummyMav() {
        return null;
    }

    @Test
    void supportsReturnType_mav_true() throws Exception {
        assertTrue(resolver.supportsReturnType(mavParam(), mappingContext));
    }

    @Test
    void supportsReturnType_nonMav_false() throws Exception {
        MethodParameter p = mock(MethodParameter.class);
        when(p.getParameterType()).thenReturn((Class) String.class);
        assertFalse(resolver.supportsReturnType(p, mappingContext));
    }

    @Test
    void supportsReturnValue_referenceMav_true() {
        ModelAndView mav = new ModelAndView("home");
        assertTrue(resolver.supportsReturnValue(mav, req, resp));
    }

    @Test
    void supportsReturnValue_nonMav_false() {
        assertFalse(resolver.supportsReturnValue("home", req, resp));
    }

    @Test
    void supportsReturnValue_clearedMav_false() {
        ModelAndView mav = new ModelAndView("home");
        mav.clear();
        assertFalse(resolver.supportsReturnValue(mav, req, resp));
    }

    @Test
    void supportsReturnValue_viewMav_false() {
        ModelAndView mav = new ModelAndView(mock(org.springframework.web.servlet.View.class));
        assertFalse(resolver.supportsReturnValue(mav, req, resp), "非引用(直接 View)类型不支持");
    }

    @Test
    void resolveReturnValue_viewNameNull_returns() throws Exception {
        ModelAndView mav = new ModelAndView();
        resolver.resolveReturnValue(mav, mavParam(), req, resp);
        verify(resp, never()).setHandled();
    }

    @Test
    void resolveReturnValue_viewNotFound_throws() throws Exception {
        ModelAndView mav = new ModelAndView("missing");
        when(viewResolverRegistry.resolve(eq("missing"), eq(req))).thenReturn(null);
        assertThrows(IllegalArgumentException.class, () -> resolver.resolveReturnValue(mav, mavParam(), req, resp),
                "未解析视图不得静默产出空白 200");
        verify(resp, never()).setHandled();
    }

    @Test
    void resolveReturnValue_rendersView_withModel() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(req.getRequestContext()).thenReturn(requestContext);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());

        View view = mock(View.class);
        when(view.getContentType()).thenReturn("text/html;charset=UTF-8");
        when(viewResolverRegistry.resolve(eq("home"), eq(req))).thenReturn(view);

        ModelAndView mav = new ModelAndView("home");
        mav.addObject("name", "Perf");
        resolver.resolveReturnValue(mav, mavParam(), req, resp);

        verify(resp).setHandled();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> modelCaptor = ArgumentCaptor.forClass(Map.class);
        verify(view).render(modelCaptor.capture(), eq(req), eq(resp));
        // 用例名强调 withModel：MAV 里的模型必须真的交到视图渲染，丢字段即失败
        assertEquals("Perf", modelCaptor.getValue().get("name"));
        assertEquals("text/html;charset=UTF-8", headers.getFirst(HttpHeaders.CONTENT_TYPE));
    }

    @Test
    void resolveReturnValue_setsStatusCode_fromMav() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(req.getRequestContext()).thenReturn(requestContext);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());

        View view = mock(View.class);
        when(view.getContentType()).thenReturn(null);
        when(viewResolverRegistry.resolve(eq("home"), eq(req))).thenReturn(view);
        when(resp.getCharacterEncoding()).thenReturn(null);

        ModelAndView mav = new ModelAndView("home");
        mav.setStatus(HttpStatus.CREATED);
        resolver.resolveReturnValue(mav, mavParam(), req, resp);

        verify(resp).setStatusCode(HttpStatus.CREATED);
        verify(resp).setHandled();
        assertTrue(headers.getFirst(HttpHeaders.CONTENT_TYPE).startsWith("text/html;charset=UTF-8"));
    }

    @Test
    void resolveReturnValue_redirectView_sets302() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(req.getRequestContext()).thenReturn(requestContext);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());
        when(req.getWebContext()).thenReturn(webContext);
        when(webContext.getContextPath()).thenReturn("/app");

        ModelAndView mav = new ModelAndView("redirect:/home");
        resolver.resolveReturnValue(mav, mavParam(), req, resp);

        // 用例名是 sets302，状态码必须被断言：只校验 Location 时，返回 200 空 body 的错误实现也能过
        verify(resp).setStatusCode(HttpStatus.FOUND);
        verify(resp).setHandled();
        assertEquals("/app/home", headers.getFirst(HttpHeaders.LOCATION), "Location 应精确拼接 context-path");
    }

    @Test
    void resolveReturnValue_forward_delegatesWithModel() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(req.getRequestContext()).thenReturn(requestContext);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());
        when(req.getWebContext()).thenReturn(webContext);
        ForwardDispatcher dispatcher = mock(ForwardDispatcher.class);
        when(webContext.getWebComponent(ForwardDispatcher.class)).thenReturn(dispatcher);

        ModelAndView mav = new ModelAndView("forward:/view/target");
        mav.addObject("name", "Perf");
        resolver.resolveReturnValue(mav, mavParam(), req, resp);

        verify(dispatcher).forward(eq("/view/target"), argThat(m -> "Perf".equals(m.get("name"))), eq(req), eq(resp));
        verify(resp).setHandled();
        assertNull(headers.getFirst(HttpHeaders.CONTENT_TYPE), "forward 自身无响应体");
    }

    @Test
    void resolveReturnValue_redirect_preservesCustom3xxStatus() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(req.getRequestContext()).thenReturn(requestContext);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(requestContext).setAttribute(any(RequestAttribute.class), any());
        when(req.getWebContext()).thenReturn(webContext);
        when(webContext.getContextPath()).thenReturn("/app");

        ModelAndView mav = new ModelAndView("redirect:/home");
        mav.setStatus(HttpStatus.MOVED_PERMANENTLY);
        resolver.resolveReturnValue(mav, mavParam(), req, resp);

        verify(resp, atLeastOnce()).setStatusCode(HttpStatus.MOVED_PERMANENTLY);
        verify(resp, never()).setStatusCode(HttpStatus.FOUND);
        assertNull(headers.getFirst(HttpHeaders.CONTENT_TYPE));
    }

    @Test
    void getOrder_low() {
        assertEquals(Integer.MAX_VALUE - 200, resolver.getOrder());
    }
}
