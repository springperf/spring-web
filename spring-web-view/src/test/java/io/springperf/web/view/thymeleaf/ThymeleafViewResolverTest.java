package io.springperf.web.view.thymeleaf;

import io.springperf.web.context.ApplicationProperties;
import io.springperf.web.context.WebContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.view.View;
import io.springperf.web.view.ViewProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ThymeleafViewResolverTest {

    private ApplicationProperties props;
    private WebContext webContext;

    @BeforeEach
    void setUp() {
        props = mock(ApplicationProperties.class);
        when(props.get(ViewProperties.THYMELEAF_PREFIX, ViewProperties.THYMELEAF_PREFIX_DEFAULT)).thenReturn("templates/");
        when(props.get(ViewProperties.THYMELEAF_SUFFIX, ViewProperties.THYMELEAF_SUFFIX_DEFAULT)).thenReturn(".html");
        // cache / enabled 由 ViewProperties.resolveBoolean 经 props.get(key, null) 读取，
        // 不能用 getBoolean 打桩（产品代码从不调用它）。未配置即回退默认 true；
        // 需要覆盖 false 的用例在方法内用 props.get(eq(KEY), isNull()) 精确桩。
        when(props.get(ViewProperties.THYMELEAF_ENCODING, ViewProperties.THYMELEAF_ENCODING_DEFAULT))
                .thenReturn("UTF-8");
        webContext = mock(WebContext.class);
        when(webContext.getProps()).thenReturn(props);
    }

    private ThymeleafViewResolver buildResolver() {
        ThymeleafViewResolver resolver = new ThymeleafViewResolver();
        resolver.initWithWebContext(webContext);
        return resolver;
    }

    @Test
    void resolveViewName_existingTemplate_returnsView() throws Exception {
        ThymeleafViewResolver resolver = buildResolver();
        View view = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));
        assertNotNull(view);
    }

    @Test
    void resolveViewName_missingTemplate_returnsNull() throws Exception {
        ThymeleafViewResolver resolver = buildResolver();
        assertNull(resolver.resolveViewName("does-not-exist", Locale.US, mock(WebServerHttpRequest.class)));
    }

    @Test
    void viewRender_rendersTemplateWithModel() throws Exception {
        ThymeleafViewResolver resolver = buildResolver();
        View view = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));

        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        when(req.getLocale()).thenReturn(Locale.US);
        WebContext wc = mock(WebContext.class);
        when(wc.getContextPath()).thenReturn("");
        when(req.getWebContext()).thenReturn(wc);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(resp.getBody()).thenReturn(body);

        Map<String, Object> model = new HashMap<>();
        model.put("name", "Perf");
        view.render(model, req, resp);

        String output = new String(body.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(output.contains("Hello, <span>Perf</span>!"), "表达式必须在正确位置求值: " + output);
        assertFalse(output.contains(">world<"), "模板占位文本应被 model 值替换: " + output);
    }

    @Test
    void viewRender_nameWithRecognizedExtension_rendersThatTemplateAsIs() throws Exception {
        // 与原生 Spring MVC 一致：视图名已带可识别扩展名（.json/.xml/...）时按原名解析，不再追加 .html。
        ThymeleafViewResolver resolver = buildResolver();
        View view = resolver.resolveViewName("hello.json", Locale.US, mock(WebServerHttpRequest.class));
        assertNotNull(view, "hello.json 应解析到 templates/hello.json");

        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        when(req.getLocale()).thenReturn(Locale.US);
        WebContext wc = mock(WebContext.class);
        when(wc.getContextPath()).thenReturn("");
        when(req.getWebContext()).thenReturn(wc);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(resp.getBody()).thenReturn(body);

        Map<String, Object> model = new HashMap<>();
        model.put("name", "JsonView");
        view.render(model, req, resp);

        String output = new String(body.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(output.contains("\"name\":\"JsonView\""), "带可识别扩展名的视图名应渲染 hello.json: " + output);
    }

    @Test
    void viewRender_nameWithSuffix_rendersSameTemplate() throws Exception {
        ThymeleafViewResolver resolver = buildResolver();
        View view = resolver.resolveViewName("hello.html", Locale.US, mock(WebServerHttpRequest.class));
        assertNotNull(view, "带后缀的视图名应能解析");

        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        when(req.getLocale()).thenReturn(Locale.US);
        WebContext wc = mock(WebContext.class);
        when(wc.getContextPath()).thenReturn("");
        when(req.getWebContext()).thenReturn(wc);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(resp.getBody()).thenReturn(body);

        Map<String, Object> model = new HashMap<>();
        model.put("name", "Suffix");
        view.render(model, req, resp);

        String output = new String(body.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(output.contains("Hello, <span>Suffix</span>!"),
                "TemplateEngine 必须收到去掉后缀的模板名，否则会去找 hello.html.html: " + output);
    }

    @Test
    void viewRender_nonStandardSuffix_rendersTheCheckedResource() throws Exception {
        // 非标准后缀（Thymeleaf 不识别的扩展名）下，存在性检查算出的 hello.tpl
        // 必须与引擎实际渲染的资源一致；否则会「检查命中、渲染找 hello.tpl.tpl」。
        when(props.get(ViewProperties.THYMELEAF_SUFFIX, ViewProperties.THYMELEAF_SUFFIX_DEFAULT)).thenReturn(".tpl");
        ThymeleafViewResolver resolver = buildResolver();
        View view = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));
        assertNotNull(view, "templates/hello.tpl 应能被解析");

        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        when(req.getLocale()).thenReturn(Locale.US);
        WebContext wc = mock(WebContext.class);
        when(wc.getContextPath()).thenReturn("");
        when(req.getWebContext()).thenReturn(wc);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(resp.getBody()).thenReturn(body);

        view.render(java.util.Collections.singletonMap("name", "Tpl"), req, resp);

        String output = new String(body.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(output.contains("Tpl, <span>Tpl</span>!"), "非标准后缀下必须渲染 hello.tpl，而不是 hello.tpl.tpl: " + output);
    }

    @Test
    void initWithWebContext_registersDefaultProviderWhenAbsent() {
        ThymeleafViewResolver resolver = new ThymeleafViewResolver();
        resolver.initWithWebContext(webContext);

        // getWebComponentWithDefault 被调用于注册默认 provider
        verify(webContext).getWebComponentWithDefault(
                eq(io.springperf.web.view.WebExchangeProvider.class),
                any(io.springperf.web.view.DefaultWebExchangeProvider.class));
        // 随后取全量 provider 列表
        verify(webContext).getWebComponents(io.springperf.web.view.WebExchangeProvider.class);
    }

    @Test
    void viewRender_usesCustomProviderFromContainer() throws Exception {
        // 容器中存在自定义 provider（如 Servlet 场景）时应被选中
        io.springperf.web.view.WebExchangeProvider custom = mock(io.springperf.web.view.WebExchangeProvider.class);
        when(custom.supports(any(WebServerHttpRequest.class))).thenReturn(true);
        when(custom.createExchange(any(WebServerHttpRequest.class), any(WebServerHttpResponse.class)))
                .thenAnswer(inv -> new io.springperf.web.view.DefaultWebExchangeProvider()
                        .createExchange(inv.getArgument(0), inv.getArgument(1)));
        when(webContext.getWebComponents(io.springperf.web.view.WebExchangeProvider.class))
                .thenReturn(java.util.Collections.singletonList(custom));

        ThymeleafViewResolver resolver = buildResolver();
        View view = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));

        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        when(req.getLocale()).thenReturn(Locale.US);
        WebContext wc = mock(WebContext.class);
        when(wc.getContextPath()).thenReturn("");
        when(req.getWebContext()).thenReturn(wc);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        when(resp.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);
        when(resp.getBody()).thenReturn(new ByteArrayOutputStream());

        view.render(new HashMap<>(), req, resp);

        verify(custom).createExchange(req, resp);
    }

    @Test
    void resolveViewName_cached_returnsSameViewInstance() throws Exception {
        ThymeleafViewResolver resolver = buildResolver();
        View first = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));
        View second = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));
        assertSame(first, second, "模板缓存开启时同一视图名应复用同一 View 实例");
    }

    @Test
    void resolveViewName_cacheDisabled_returnsFreshView() throws Exception {
        when(props.get(ViewProperties.THYMELEAF_CACHE, null)).thenReturn("false");
        ThymeleafViewResolver resolver = buildResolver();
        View first = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));
        View second = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));
        assertNotSame(first, second, "cache=false 必须保持热改语义，不缓存 View");
    }

    @Test
    void resolveViewName_enabledFalse_isDisabledAndReturnsNull() throws Exception {
        when(props.get(ViewProperties.THYMELEAF_ENABLED, null)).thenReturn("false");
        ThymeleafViewResolver resolver = buildResolver();
        assertFalse(resolver.isEnabled());
        assertNull(resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class)));
    }

    @Test
    void getOrder_defaultIsDeterministic() {
        assertEquals(ViewProperties.THYMELEAF_ORDER_DEFAULT, buildResolver().getOrder());
        assertTrue(ViewProperties.THYMELEAF_ORDER_DEFAULT < ViewProperties.FREEMARKER_ORDER_DEFAULT);
        assertTrue(ViewProperties.FREEMARKER_ORDER_DEFAULT < ViewProperties.BEETL_ORDER_DEFAULT);
        assertTrue(ViewProperties.BEETL_ORDER_DEFAULT < ViewProperties.JSP_ORDER_DEFAULT);
    }

    @Test
    void selectProvider_prefersFirstSupportingProvider() {
        io.springperf.web.view.WebExchangeProvider first = mock(io.springperf.web.view.WebExchangeProvider.class);
        when(first.supports(any(WebServerHttpRequest.class))).thenReturn(false);
        io.springperf.web.view.WebExchangeProvider second = mock(io.springperf.web.view.WebExchangeProvider.class);
        when(second.supports(any(WebServerHttpRequest.class))).thenReturn(true);
        when(webContext.getWebComponents(io.springperf.web.view.WebExchangeProvider.class))
                .thenReturn(java.util.Arrays.asList(first, second));

        ThymeleafViewResolver resolver = buildResolver();
        assertSame(second, resolver.selectProvider(mock(WebServerHttpRequest.class)));
    }

    @Test
    void selectProvider_noMatch_fallsBackToDefault() {
        when(webContext.getWebComponents(io.springperf.web.view.WebExchangeProvider.class))
                .thenReturn(java.util.Collections.emptyList());
        ThymeleafViewResolver resolver = buildResolver();
        assertInstanceOf(io.springperf.web.view.DefaultWebExchangeProvider.class,
                resolver.selectProvider(mock(WebServerHttpRequest.class)));
    }

    @Test
    void initWithWebContext_invalidMode_failsFast() {
        when(props.get(ViewProperties.THYMELEAF_MODE, ViewProperties.THYMELEAF_MODE_DEFAULT)).thenReturn("NOT_A_MODE");
        IllegalStateException ex = assertThrows(IllegalStateException.class, this::buildResolver);
        assertTrue(ex.getMessage().contains(ViewProperties.THYMELEAF_MODE));
    }

    @Test
    void invalidateCache_reloadsView() throws Exception {
        ThymeleafViewResolver resolver = buildResolver();
        View first = resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class));
        assertSame(first, resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class)));

        resolver.invalidateCache();
        assertNotSame(first, resolver.resolveViewName("hello", Locale.US, mock(WebServerHttpRequest.class)));
    }

    @Test
    void invalidateCache_clearsEngineTemplateCache() throws Exception {
        ThymeleafViewResolver resolver = buildResolver();
        org.thymeleaf.TemplateEngine engine = mock(org.thymeleaf.TemplateEngine.class);
        java.lang.reflect.Field field = ThymeleafViewResolver.class.getDeclaredField("templateEngine");
        field.setAccessible(true);
        field.set(resolver, engine);

        resolver.invalidateCache();

        verify(engine).clearTemplateCache();
    }
}
