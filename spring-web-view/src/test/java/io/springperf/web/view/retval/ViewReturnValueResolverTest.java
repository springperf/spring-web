package io.springperf.web.view.retval;

import io.springperf.web.context.ApplicationProperties;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.mapping.MappingHandlerMethod;
import io.springperf.web.core.mapping.MappingRegistry;
import io.springperf.web.core.mapping.MappingResult;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.core.model.ModelContext;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.core.view.ForwardDispatcher;
import io.springperf.web.view.ForwardView;
import io.springperf.web.view.RedirectView;
import io.springperf.web.view.View;
import io.springperf.web.view.ViewProperties;
import io.springperf.web.view.ViewResolverRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.method.HandlerMethod;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ViewReturnValueResolverTest {

    @Mock
    WebContext webContext;
    @Mock
    MappingRegistry mappingRegistry;
    @Mock
    ViewResolverRegistry viewResolverRegistry;
    @Mock
    ApplicationProperties props;

    /** buildResolver 构造的真实视图方法，用于断言 initComponentPhase2 确实写入了 VIEW_NAME_KEY。 */
    private PathMappingContext viewMapping;

    private ViewReturnValueResolver buildResolver() throws Exception {
        viewMapping = new PathMappingContext(
                new HandlerMethod(new TestController(), TestController.class.getMethod("view")),
                Collections.emptyList(), "/view");
        // mappingRegistry 相关 stub 仅 initComponentPhase2 使用，运行时用例不需要 → lenient
        org.mockito.Mockito.lenient().when(mappingRegistry.getMappingContextList())
                .thenReturn(Collections.singletonList(viewMapping));
        org.mockito.Mockito.lenient().when(webContext.getWebComponent(MappingRegistry.class))
                .thenReturn(mappingRegistry);
        when(webContext.getWebComponentWithDefault(eq(ViewResolverRegistry.class), any()))
                .thenReturn(viewResolverRegistry);

        ViewReturnValueResolver resolver = new ViewReturnValueResolver();
        resolver.initWithWebContext(webContext);
        return resolver;
    }

    private void assertViewNameKeyMarked() throws Exception {
        assertEquals(Boolean.TRUE, viewMapping.get(viewNameKey()),
                "initComponentPhase2 必须给 String 视图方法写入 VIEW_NAME_KEY，删掉它视图会退化成 JSON 文本");
    }

    @SuppressWarnings("unchecked")
    private static io.springperf.web.core.mapping.MappingCacheKey<Boolean> viewNameKey() throws Exception {
        java.lang.reflect.Field field = ViewReturnValueResolver.class.getDeclaredField("VIEW_NAME_KEY");
        field.setAccessible(true);
        return (io.springperf.web.core.mapping.MappingCacheKey<Boolean>) field.get(null);
    }

    private void stubEngine(String engine) {
        when(webContext.getProps()).thenReturn(props);
        // 默认值是编译期常量，宽松匹配第二个参数可避免默认值调整后桩参数失配
        when(props.get(eq(ViewProperties.ENGINE), any())).thenReturn(engine);
    }

    // ==================== 运行时主路径 ====================

    @Test
    void supportsReturnType_usesViewNameCacheKey() throws Exception {
        ViewReturnValueResolver resolver = buildResolver();
        MappingHandlerMethod mapping = mock(MappingHandlerMethod.class);
        when(mapping.get(viewNameKey())).thenReturn(Boolean.TRUE);
        assertTrue(resolver.supportsReturnType(null, mapping));

        when(mapping.get(viewNameKey())).thenReturn(null);
        assertFalse(resolver.supportsReturnType(null, mapping));
    }

    @Test
    void supportsReturnValue_redirectRequiresViewMethod() throws Exception {
        // redirect: 前缀仅对"视图方法"生效（与 plain view 一致）：@ResponseBody 方法返回
        // "redirect:/x" 字符串应作为 JSON 输出，不能被劫持成 302
        ViewReturnValueResolver resolver = new ViewReturnValueResolver();
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        RequestContext ctx = mock(RequestContext.class);
        when(req.getRequestContext()).thenReturn(ctx);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(ctx.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ctx).setAttribute(any(RequestAttribute.class), any());

        // 无匹配 MappingContext（非视图方法）→ 不支持
        assertFalse(resolver.supportsReturnValue("redirect:/home", req, null));

        // 视图方法（VIEW_NAME_KEY=TRUE）→ 支持
        PathMappingContext mapping = mock(PathMappingContext.class);
        when(mapping.get(viewNameKey())).thenReturn(Boolean.TRUE);
        MappingResult.set(req, MappingResult.matched(mapping));
        assertTrue(resolver.supportsReturnValue("redirect:/home", req, null));
    }

    @Test
    void supportsReturnValue_nonStringFalse() {
        ViewReturnValueResolver resolver = new ViewReturnValueResolver();
        assertFalse(resolver.supportsReturnValue(123, null, null));
    }

    @Test
    void supportsReturnValue_plainViewRequiresViewNameKey() throws Exception {
        ViewReturnValueResolver resolver = new ViewReturnValueResolver();
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        RequestContext ctx = mock(RequestContext.class);
        when(req.getRequestContext()).thenReturn(ctx);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(ctx.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ctx).setAttribute(any(RequestAttribute.class), any());

        // 无 MappingContext → 不支持
        assertFalse(resolver.supportsReturnValue("home", req, null));

        // 有 matched MappingContext 且 VIEW_NAME_KEY=TRUE → 支持
        PathMappingContext mapping = mock(PathMappingContext.class);
        when(mapping.get(viewNameKey())).thenReturn(Boolean.TRUE);
        MappingResult.set(req, MappingResult.matched(mapping));
        assertTrue(resolver.supportsReturnValue("home", req, null));
    }

    @Test
    void resolveReturnValue_redirect_sets302AndLocation() throws Exception {
        ViewReturnValueResolver resolver = buildResolver();
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        RequestContext ctx = mock(RequestContext.class);
        HttpHeaders headers = new HttpHeaders();
        when(req.getRequestContext()).thenReturn(ctx);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(ctx.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ctx).setAttribute(any(RequestAttribute.class), any());
        when(resp.getHeaders()).thenReturn(headers);
        when(req.getWebContext()).thenReturn(webContext);
        when(webContext.getContextPath()).thenReturn("/api");

        resolver.resolveReturnValue("redirect:/home", null, req, resp);

        verify(resp).setHandled();
        verify(resp).setStatusCode(HttpStatus.FOUND);
        assertEquals("/api/home", headers.getFirst(HttpHeaders.LOCATION),
                "302 Location 应为 context-path + 视图路径，实际: " + headers.getFirst(HttpHeaders.LOCATION));
        assertNull(headers.getFirst(HttpHeaders.CONTENT_TYPE), "302 无响应体，不应声明 text/html");
    }

    @Test
    void resolveView_redirectReusesCachedInstance() {
        ViewReturnValueResolver resolver = new ViewReturnValueResolver();

        View first = resolver.resolveView("redirect:/home", null, null);
        View second = resolver.resolveView("redirect:/home", null, null);
        View other = resolver.resolveView("redirect:/other", null, null);

        assertSame(first, second, "相同 redirect 视图名应复用同一个 RedirectView");
        assertNotSame(first, other, "不同 redirect 目标不能串用缓存");
    }

    @Test
    void resolveView_forwardReusesCachedInstance() {
        ViewReturnValueResolver resolver = new ViewReturnValueResolver();

        View first = resolver.resolveView("forward:/view/target", null, null);
        View second = resolver.resolveView("forward:/view/target", null, null);
        View other = resolver.resolveView("forward:/view/other", null, null);

        assertSame(first, second, "相同 forward 视图名应复用同一个 ForwardView");
        assertNotSame(first, other, "不同 forward 目标不能串用缓存");
        assertEquals("/view/target", ((ForwardView) first).getForwardPath());
    }

    @Test
    void resolveReturnValue_forward_delegatesWithoutContentType() throws Exception {
        ViewReturnValueResolver resolver = buildResolver();
        ForwardDispatcher dispatcher = mock(ForwardDispatcher.class);
        when(webContext.getWebComponent(ForwardDispatcher.class)).thenReturn(dispatcher);
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        RequestContext ctx = mock(RequestContext.class);
        HttpHeaders headers = new HttpHeaders();
        when(req.getRequestContext()).thenReturn(ctx);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(ctx.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ctx).setAttribute(any(RequestAttribute.class), any());
        when(resp.getHeaders()).thenReturn(headers);
        when(req.getWebContext()).thenReturn(webContext);

        resolver.resolveReturnValue("forward:/view/target", null, req, resp);

        verify(dispatcher).forward(eq("/view/target"), any(), eq(req), eq(resp));
        verify(resp).setHandled();
        assertNull(headers.getFirst(HttpHeaders.CONTENT_TYPE), "forward 自身无响应体，不应设置 Content-Type");
    }

    @Test
    void resolveReturnValue_plainView_renders() throws Exception {
        ViewReturnValueResolver resolver = buildResolver();
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        RequestContext ctx = mock(RequestContext.class);
        HttpHeaders headers = new HttpHeaders();
        View view = mock(View.class);
        when(view.getContentType()).thenReturn("text/html;charset=UTF-8");
        when(req.getRequestContext()).thenReturn(ctx);
        Map<RequestAttribute<?>, Object> attrs = new HashMap<>();
        when(ctx.getAttribute(any(RequestAttribute.class))).thenAnswer(inv -> attrs.get(inv.getArgument(0)));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ctx).setAttribute(any(RequestAttribute.class), any());
        when(resp.getHeaders()).thenReturn(headers);
        when(viewResolverRegistry.resolve(eq("home"), eq(req))).thenReturn(view);

        ModelMap model = ModelContext.getOrCreate(req);
        model.addAttribute("marker", "from-controller");

        resolver.resolveReturnValue("home", null, req, resp);

        verify(resp).setHandled();
        verify(view).render(argThat(m -> m == model && "from-controller".equals(m.get("marker"))),
                eq(req), eq(resp));
        assertEquals("text/html;charset=UTF-8", headers.getFirst(HttpHeaders.CONTENT_TYPE));
    }

    @Test
    void resolveReturnValue_noView_throwsIllegalArgument() throws Exception {
        // 视图名无法解析：必须 fail（500），而非静默返回 200 + 空白 body
        ViewReturnValueResolver resolver = buildResolver();
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(viewResolverRegistry.resolve(eq("missing"), eq(req))).thenReturn(null);

        assertThrows(IllegalArgumentException.class,
                () -> resolver.resolveReturnValue("missing", null, req, resp));

        verify(resp, never()).setHandled();
        verify(resp, never()).setStatusCode(any());
    }

    // ==================== 配置期 fail-fast ====================

    @Test
    void engineNotDisabled_withoutResolver_failsFast() throws Exception {
        // 未显式禁用引擎且无 ViewResolver：String 视图方法应触发 fail-fast
        stubEngine(ViewProperties.ENGINE_DEFAULT);
        when(viewResolverRegistry.hasViewResolvers()).thenReturn(false);

        ViewReturnValueResolver resolver = buildResolver();
        assertThrows(IllegalStateException.class, resolver::initComponentPhase2);
    }

    @Test
    void engineNone_withoutResolver_skipsFailFast() throws Exception {
        // 显式 engine=none：仅 redirect 场景，不应 fail-fast；
        // 但仍必须打上 VIEW_NAME_KEY，否则 redirect: 也会退化成 JSON 文本
        stubEngine("none");
        when(viewResolverRegistry.hasViewResolvers()).thenReturn(false);

        ViewReturnValueResolver resolver = buildResolver();
        assertDoesNotThrow(resolver::initComponentPhase2);
        assertViewNameKeyMarked();
    }

    @Test
    void engineNone_mixedList_failsFast() throws Exception {
        // none 只能单独使用：混写必须在启动期中断，不能静默跳过 fail-fast
        stubEngine("none,thymeleaf");
        when(viewResolverRegistry.hasViewResolvers()).thenReturn(false);

        ViewReturnValueResolver resolver = buildResolver();
        IllegalStateException ex = assertThrows(IllegalStateException.class, resolver::initComponentPhase2);
        assertTrue(ex.getMessage().contains("must be used alone"));
    }

    @Test
    void engineInvalidValue_failsFast() throws Exception {
        stubEngine("thymeleaf,typo");
        when(viewResolverRegistry.hasViewResolvers()).thenReturn(false);

        ViewReturnValueResolver resolver = buildResolver();
        IllegalStateException ex = assertThrows(IllegalStateException.class, resolver::initComponentPhase2);
        assertTrue(ex.getMessage().contains(ViewProperties.ENGINE));
        assertTrue(ex.getMessage().contains("typo"));
    }

    @Test
    void withResolver_noFailFast() throws Exception {
        // 有 ViewResolver 注册：String 视图方法正常放行（无需读取引擎配置）
        when(viewResolverRegistry.hasViewResolvers()).thenReturn(true);

        ViewReturnValueResolver resolver = buildResolver();
        assertDoesNotThrow(resolver::initComponentPhase2);
        assertViewNameKeyMarked();
    }

    @Test
    void initComponentPhase2_marksStringViewMethodsOnly() throws Exception {
        class Controller {
            public String home() {
                return "home";
            }

            @ResponseBody
            public String api() {
                return "api";
            }

            public int count() {
                return 1;
            }
        }
        PathMappingContext view = new PathMappingContext(
                new HandlerMethod(new Controller(), Controller.class.getMethod("home")),
                Collections.emptyList(), "/home");
        PathMappingContext json = new PathMappingContext(
                new HandlerMethod(new Controller(), Controller.class.getMethod("api")),
                Collections.emptyList(), "/api");
        PathMappingContext nonString = new PathMappingContext(
                new HandlerMethod(new Controller(), Controller.class.getMethod("count")),
                Collections.emptyList(), "/count");
        when(mappingRegistry.getMappingContextList()).thenReturn(java.util.Arrays.asList(view, json, nonString));
        when(webContext.getWebComponent(MappingRegistry.class)).thenReturn(mappingRegistry);
        when(webContext.getWebComponentWithDefault(eq(ViewResolverRegistry.class), any()))
                .thenReturn(viewResolverRegistry);
        when(viewResolverRegistry.hasViewResolvers()).thenReturn(true);

        ViewReturnValueResolver resolver = new ViewReturnValueResolver();
        resolver.initWithWebContext(webContext);
        assertDoesNotThrow(resolver::initComponentPhase2);

        assertEquals(Boolean.TRUE, view.get(viewNameKey()));
        assertNull(json.get(viewNameKey()), "@ResponseBody 方法不得被标记为视图方法");
        assertNull(nonString.get(viewNameKey()), "非 String 返回值不得被标记为视图方法");
    }

    @Test
    void initComponentPhase2_marksAsyncStringViewMethods() throws Exception {
        class Controller {
            public java.util.concurrent.CompletableFuture<String> asyncView() {
                return null;
            }

            @ResponseBody
            public java.util.concurrent.CompletableFuture<String> asyncApi() {
                return null;
            }

            public java.util.concurrent.CompletableFuture<Integer> asyncNonString() {
                return null;
            }
        }
        PathMappingContext async = new PathMappingContext(
                new HandlerMethod(new Controller(), Controller.class.getMethod("asyncView")), Collections.emptyList(),
                "/async-view");
        PathMappingContext asyncJson = new PathMappingContext(
                new HandlerMethod(new Controller(), Controller.class.getMethod("asyncApi")), Collections.emptyList(),
                "/async-api");
        PathMappingContext asyncNonString = new PathMappingContext(
                new HandlerMethod(new Controller(), Controller.class.getMethod("asyncNonString")),
                Collections.emptyList(), "/async-non-string");
        when(mappingRegistry.getMappingContextList()).thenReturn(java.util.Arrays.asList(async, asyncJson, asyncNonString));
        when(webContext.getWebComponent(MappingRegistry.class)).thenReturn(mappingRegistry);
        when(webContext.getWebComponentWithDefault(eq(ViewResolverRegistry.class), any()))
                .thenReturn(viewResolverRegistry);
        when(viewResolverRegistry.hasViewResolvers()).thenReturn(true);

        ViewReturnValueResolver resolver = new ViewReturnValueResolver();
        resolver.initWithWebContext(webContext);
        assertDoesNotThrow(resolver::initComponentPhase2);

        assertEquals(Boolean.TRUE, async.get(viewNameKey()), "异步内层泛型为 String 的方法必须标记，否则重放的视图名会退化成文本 200");
        assertNull(asyncJson.get(viewNameKey()), "@ResponseBody 异步方法不得被标记为视图方法");
        assertNull(asyncNonString.get(viewNameKey()), "异步内层泛型非 String 不得被标记为视图方法");
    }

    @Test
    void initComponentPhase2_noMappingRegistry_returnsEarly() throws Exception {
        when(webContext.getWebComponent(MappingRegistry.class)).thenReturn(null);
        when(webContext.getWebComponentWithDefault(eq(ViewResolverRegistry.class), any()))
                .thenReturn(viewResolverRegistry);

        ViewReturnValueResolver resolver = new ViewReturnValueResolver();
        resolver.initWithWebContext(webContext);
        assertDoesNotThrow(resolver::initComponentPhase2);
        verify(mappingRegistry, never()).getMappingContextList();
    }

    // ==================== 统一渲染入口 ====================

    @Test
    void renderView_success_marksHandledAfterRender() throws Exception {
        View view = mock(View.class);
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);

        ViewReturnValueResolver.renderView(view, Collections.emptyMap(), req, resp);

        InOrder order = inOrder(view, resp);
        order.verify(view).render(any(), eq(req), eq(resp));
        order.verify(resp).setHandled();
        verify(resp, never()).resetBuffer();
    }

    @Test
    void renderView_failure_resetsBufferAndDoesNotMarkHandled() throws Exception {
        IllegalStateException boom = new IllegalStateException("render failed");
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(resp.getBody()).thenReturn(body);
        View view = (model, request, response) -> {
            response.getBody().write("PARTIAL-HTML".getBytes(StandardCharsets.UTF_8));
            throw boom;
        };

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> ViewReturnValueResolver.renderView(view, Collections.emptyMap(), req, resp));

        assertSame(boom, thrown, "渲染异常必须原样抛出");
        // 仅守卫用例自身的前置条件：mock 的 resetBuffer() 不会清空这个流，不能当作产品行为的证据
        assertTrue(body.size() > 0, "用例须先写出半截页面，否则无法证明 resetBuffer 的必要性");
        verify(resp).resetBuffer();
        verify(resp, never()).setHandled();
    }

    // ==================== Content-Type ====================

    @Test
    void applyContentType_customCharset_syncsResponseEncoding() {
        View view = mock(View.class);
        when(view.getContentType()).thenReturn("text/html;charset=ISO-8859-1");
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);

        ViewReturnValueResolver.applyContentType(view, resp);

        assertEquals("text/html;charset=ISO-8859-1", headers.getFirst(HttpHeaders.CONTENT_TYPE));
        verify(resp).setCharacterEncoding(StandardCharsets.ISO_8859_1);
    }

    @Test
    void applyContentType_nullContentType_fallsBackToResponseEncoding() {
        View view = mock(View.class);
        when(view.getContentType()).thenReturn(null);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_16BE);

        ViewReturnValueResolver.applyContentType(view, resp);

        assertEquals("text/html;charset=UTF-16BE", headers.getFirst(HttpHeaders.CONTENT_TYPE));
        // 该分支只读取响应编码拼进 Content-Type，不应反过来改写响应编码
        verify(resp, never()).setCharacterEncoding(any());
    }

    @Test
    void applyContentType_defaultContentType_cachedPerCharset() {
        View view = mock(View.class);
        when(view.getContentType()).thenReturn(null);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);

        ViewReturnValueResolver.applyContentType(view, resp);
        String first = headers.getFirst(HttpHeaders.CONTENT_TYPE);
        headers.clear();
        ViewReturnValueResolver.applyContentType(view, resp);

        assertEquals("text/html;charset=UTF-8", first);
        assertSame(first, headers.getFirst(HttpHeaders.CONTENT_TYPE),
                "默认 Content-Type 应按 charset 缓存，不再每渲染拼接字符串");
    }

    @Test
    void applyContentType_customContentTypeWithoutCharset_appendsResponseCharset() {
        View view = mock(View.class);
        when(view.getContentType()).thenReturn("application/xhtml+xml");
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);

        ViewReturnValueResolver.applyContentType(view, resp);

        assertEquals("application/xhtml+xml;charset=UTF-8", headers.getFirst(HttpHeaders.CONTENT_TYPE),
                "头必须声明 Writer 实际使用的编码，否则浏览器按自身默认编码解析");
        verify(resp).setCharacterEncoding(StandardCharsets.UTF_8);
    }

    @Test
    void applyContentType_customContentTypeWithoutCharset_usesNonDefaultResponseCharset() {
        View view = mock(View.class);
        when(view.getContentType()).thenReturn("application/xhtml+xml");
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_16BE);

        ViewReturnValueResolver.applyContentType(view, resp);

        assertEquals("application/xhtml+xml;charset=UTF-16BE", headers.getFirst(HttpHeaders.CONTENT_TYPE));
    }

    @Test
    void applyContentType_invalidContentType_stillFails() {
        View view = mock(View.class);
        when(view.getContentType()).thenReturn("not a media type");
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getHeaders()).thenReturn(new HttpHeaders());

        assertThrows(IllegalArgumentException.class, () -> ViewReturnValueResolver.applyContentType(view, resp),
                "解析缓存不得吞掉非法 Content-Type 的异常");
    }

    @Test
    void applyContentType_redirect_removesContentType() {
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.CONTENT_TYPE, "text/html");
        when(resp.getHeaders()).thenReturn(headers);

        ViewReturnValueResolver.applyContentType(new RedirectView("/home"), resp);

        assertNull(headers.getFirst(HttpHeaders.CONTENT_TYPE));
    }

    static class TestController {
        public String view() {
            return "hello";
        }
    }
}
