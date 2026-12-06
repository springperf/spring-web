package io.springperf.web.view.thymeleaf;

import io.springperf.web.context.WebContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.thymeleaf.web.IWebApplication;
import org.thymeleaf.web.IWebExchange;
import org.thymeleaf.web.IWebRequest;
import org.thymeleaf.web.IWebSession;

import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ThymeleafWebContextTest {

    private WebServerHttpRequest req;
    private WebServerHttpResponse resp;
    private WebContext wc;

    @BeforeEach
    void setUp() {
        req = mock(WebServerHttpRequest.class);
        resp = mock(WebServerHttpResponse.class);
        wc = mock(WebContext.class);
        when(wc.getContextPath()).thenReturn("/app");
        when(req.getWebContext()).thenReturn(wc);
        when(req.getMethodValue()).thenReturn("GET");
        when(req.getURI()).thenReturn(URI.create("http://localhost:8080/app/home?x=1"));
        when(req.getPath()).thenReturn("/home");
        when(req.getLocale()).thenReturn(Locale.US);
        when(req.getCharacterEncoding()).thenReturn(StandardCharsets.UTF_8);

        HttpHeaders headers = new HttpHeaders();
        headers.add("Accept", "text/html");
        headers.add("X-Custom", "v1");
        when(req.getHeaders()).thenReturn(headers);

        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("a", "1");
        params.add("a", "2");
        when(req.getParameterMap()).thenReturn(params);
        Map<String, String[]> paramArray = new HashMap<>();
        paramArray.put("a", new String[] { "1", "2" });
        when(req.getParameterMapArray()).thenReturn(paramArray);
    }

    private ThymeleafWebContext buildContext(Map<String, Object> model) {
        return new ThymeleafWebContext(model, Locale.US, req, resp);
    }

    @Test
    void getLocale_usesProvidedLocale() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        assertEquals(Locale.US, ctx.getLocale());
    }

    @Test
    void variables_modelBased() {
        Map<String, Object> model = new HashMap<>();
        model.put("name", "Perf");
        ThymeleafWebContext ctx = buildContext(model);
        assertTrue(ctx.containsVariable("name"));
        assertFalse(ctx.containsVariable("missing"));
        assertEquals("Perf", ctx.getVariable("name"));
        assertTrue(ctx.getVariableNames().contains("name"));
    }

    @Test
    void getExchange_returnsExchangeWithRequest() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebExchange exchange = ctx.getExchange();
        assertNotNull(exchange);
        IWebRequest request = exchange.getRequest();
        assertEquals("GET", request.getMethod());
        assertEquals("http", request.getScheme());
        assertEquals("localhost", request.getServerName());
        assertEquals(Integer.valueOf(8080), request.getServerPort());
        assertEquals("/app", request.getApplicationPath());
        assertEquals("/home", request.getPathWithinApplication());
        assertEquals("x=1", request.getQueryString());
    }

    @Test
    void exchange_getLocaleAndCharacterEncoding() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebExchange exchange = ctx.getExchange();
        assertEquals(Locale.US, exchange.getLocale());
        assertEquals("UTF-8", exchange.getCharacterEncoding());
        assertNull(exchange.getContentType());
        assertNull(exchange.getPrincipal());
        assertNull(exchange.getSession());
    }

    @Test
    void request_headers() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebRequest request = ctx.getExchange().getRequest();
        assertTrue(request.containsHeader("Accept"));
        assertTrue(request.containsHeader("X-Custom"));
        assertEquals(2, request.getHeaderCount());
        assertTrue(request.getAllHeaderNames().contains("Accept"));
        assertEquals(1, request.getHeaderValues("Accept").length);
        assertEquals("text/html", request.getHeaderValues("Accept")[0]);
        assertArrayEquals(new String[] { "v1" }, request.getHeaderMap().get("X-Custom"));
        assertEquals(0, request.getHeaderValues("missing").length);
    }

    @Test
    void request_parameters() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebRequest request = ctx.getExchange().getRequest();
        assertTrue(request.containsParameter("a"));
        assertEquals(1, request.getParameterCount());
        assertTrue(request.getAllParameterNames().contains("a"));
        assertEquals(2, request.getParameterValues("a").length);
        assertEquals("1", request.getParameterValues("a")[0]);
        assertEquals(0, request.getParameterValues("missing").length);
        assertArrayEquals(new String[] { "1", "2" }, request.getParameterMap().get("a"));
    }

    @Test
    void request_cookies_empty() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebRequest request = ctx.getExchange().getRequest();
        assertFalse(request.containsCookie("any"));
        assertEquals(0, request.getCookieCount());
        assertTrue(request.getAllCookieNames().isEmpty());
        assertTrue(request.getCookieMap().isEmpty());
        assertEquals(0, request.getCookieValues("any").length);
    }

    @Test
    void exchange_attributes() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebExchange exchange = ctx.getExchange();
        assertFalse(exchange.containsAttribute("k"));
        java.util.Set<String> names = exchange.getAllAttributeNames();
        assertTrue(names.isEmpty());
        exchange.setAttributeValue("k", "v");
        assertTrue(exchange.containsAttribute("k"));
        assertEquals("v", exchange.getAttributeValue("k"));
        assertEquals(1, exchange.getAttributeCount());
        assertTrue(names.contains("k"), "getAllAttributeNames 应返回随写入更新的活视图");
        assertTrue(exchange.getAllAttributeNames().contains("k"));
        assertTrue(exchange.getAttributeMap().containsKey("k"));
        exchange.removeAttribute("k");
        assertFalse(exchange.containsAttribute("k"));
        assertFalse(names.contains("k"));
    }

    @Test
    void exchange_transformURL() {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebExchange exchange = ctx.getExchange();
        assertEquals("http://x.com/a", exchange.transformURL("http://x.com/a"));
        assertEquals("https://x.com/a", exchange.transformURL("https://x.com/a"));
        assertEquals("//cdn.com/a", exchange.transformURL("//cdn.com/a"));
        assertEquals("/app/a", exchange.transformURL("/a"));
        assertEquals("/app/a/b", exchange.transformURL("a/b"));
        assertNull(exchange.transformURL(null));
    }

    @Test
    void sessionAttributes_injectedAsVariables() {
        // Thymeleaf 3.1 移除 #session 表达式对象后，session 属性以上下文变量形式提供
        io.springperf.web.view.WebExchangeProvider provider = sessionProvider();
        ThymeleafWebContext ctx = new ThymeleafWebContext(new HashMap<>(), Locale.US, req, resp, provider);

        assertTrue(ctx.containsVariable("user"));
        assertEquals("alice", ctx.getVariable("user"));
        assertTrue(ctx.getVariableNames().contains("user"));
    }

    @Test
    void modelOverridesSessionAttribute() {
        io.springperf.web.view.WebExchangeProvider provider = sessionProvider();
        Map<String, Object> model = new HashMap<>();
        model.put("user", "fromModel");

        ThymeleafWebContext ctx = new ThymeleafWebContext(model, Locale.US, req, resp, provider);

        assertEquals("fromModel", ctx.getVariable("user"), "model 应优先于 session 同名属性");
    }

    @Test
    void modelNullValue_overridesSessionAttribute() {
        Map<String, Object> model = new HashMap<>();
        model.put("user", null);

        ThymeleafWebContext ctx = new ThymeleafWebContext(model, Locale.US, req, resp, sessionProvider());

        assertNull(ctx.getVariable("user"), "model 显式置 null 时不得回退到 session 值");
    }

    @Test
    void noSession_modelOnly() {
        // 默认 provider 无 session：仅 model 变量
        Map<String, Object> model = new HashMap<>();
        model.put("only", "m");
        ThymeleafWebContext ctx = new ThymeleafWebContext(model, Locale.US, req, resp);

        assertEquals("m", ctx.getVariable("only"));
        assertFalse(ctx.containsVariable("user"));
    }

    @Test
    void noSession_variableNamesReadsModelWithoutCopy() {
        // 回归：无 session 时每请求 new HashMap<>(model) 是渲染热路径上的无谓分配。
        // 直接返回 model.keySet() 才能证明没有复制；model 后续变化也应立即可见。
        Map<String, Object> model = new HashMap<>();
        model.put("a", "1");
        ThymeleafWebContext ctx = new ThymeleafWebContext(model, Locale.US, req, resp);

        assertSame(model.keySet(), ctx.getVariableNames(), "无 session 时变量名集合必须是 model 的只读视图，不能复制");
        model.put("b", "2");
        assertTrue(ctx.containsVariable("b"));
        assertEquals("2", ctx.getVariable("b"));
    }

    @Test
    void sessionAndModel_variableNamesContainBoth() {
        ThymeleafWebContext ctx = new ThymeleafWebContext(new HashMap<>(), Locale.US, req, resp, sessionProvider());
        java.util.Set<String> names = ctx.getVariableNames();

        assertTrue(names.contains("user"), "session 属性应出现在变量名集合中");
        assertEquals("alice", ctx.getVariable("user"));
    }

    @Test
    void forRender_skipsVariableCopy_andExchangeExposesLayersWithOverlay() {
        WebServerHttpResponse localResp = mock(WebServerHttpResponse.class);
        Map<String, Object> model = new HashMap<>();
        model.put("name", "fromModel");
        model.put("nullable", null);

        ThymeleafWebContext ctx = ThymeleafWebContext.forRender(model, Locale.US, req, localResp,
                layeredProvider());
        assertTrue(ctx.getVariableNames().isEmpty(),
                "渲染上下文必须返回空变量名，跳过 StandardEngineContextFactory 的变量复制");

        IWebExchange exchange = ctx.getExchange();
        assertEquals("fromModel", exchange.getAttributeValue("name"), "model 优先于 delegate");
        assertTrue(exchange.containsAttribute("nullable"));
        assertNull(exchange.getAttributeValue("nullable"), "model 显式 null 必须覆盖 session 同名属性");
        assertEquals("sessUser", exchange.getAttributeValue("user"), "session 属性应可读取");
        assertEquals("sessOnly", exchange.getAttributeValue("sessionOnly"));
        assertEquals("deleg", exchange.getAttributeValue("delegateOnly"), "仅 delegate 存在的属性应保留");
        assertEquals(5, exchange.getAttributeCount());
        assertEquals(java.util.Set.of("name", "nullable", "user", "sessionOnly", "delegateOnly"),
                exchange.getAllAttributeNames());
        Map<String, Object> all = exchange.getAttributeMap();
        assertEquals("fromModel", all.get("name"));
        assertTrue(all.containsKey("nullable"));

        exchange.setAttributeValue("name", "overlay");
        assertEquals("overlay", exchange.getAttributeValue("name"));
        exchange.setAttributeValue("nullable", "nowSet");
        assertEquals("nowSet", exchange.getAttributeValue("nullable"));
        exchange.setAttributeValue("newNull", null);
        assertTrue(exchange.containsAttribute("newNull"), "显式置 null 仍保留 key（与 PerfWebExchange 一致）");
        assertNull(exchange.getAttributeValue("newNull"));

        exchange.removeAttribute("name");
        assertFalse(exchange.containsAttribute("name"));
        assertNull(exchange.getAttributeValue("name"));
        exchange.removeAttribute("delegateOnly");
        assertFalse(exchange.containsAttribute("delegateOnly"));
        assertEquals(java.util.Set.of("nullable", "user", "sessionOnly", "newNull"),
                exchange.getAllAttributeNames());
        assertEquals(4, exchange.getAttributeCount());
    }

    @Test
    void forRender_forwardsNonAttributeExchangeMethods() {
        WebServerHttpResponse localResp = mock(WebServerHttpResponse.class);
        ThymeleafWebContext ctx = ThymeleafWebContext.forRender(new HashMap<>(), Locale.US, req, localResp,
                sessionProvider());
        IWebExchange exchange = ctx.getExchange();

        assertNotNull(exchange.getRequest());
        assertNotNull(exchange.getApplication());
        assertEquals(Locale.US, exchange.getLocale());
        assertEquals("UTF-8", exchange.getCharacterEncoding());
        assertNotNull(exchange.getSession());
        assertEquals("alice", exchange.getSession().getAttributeValue("user"));
        assertEquals("/app/a", exchange.transformURL("/a"));
    }

    /** 构造一个提供 user=alice 会话的 provider。 */
    private io.springperf.web.view.WebExchangeProvider sessionProvider() {
        return new io.springperf.web.view.WebExchangeProvider() {
            @Override
            public boolean supports(WebServerHttpRequest request) {
                return true;
            }

            @Override
            public IWebExchange createExchange(WebServerHttpRequest r, WebServerHttpResponse p) {
                return new io.springperf.web.view.exchange.PerfWebExchange(r, p) {
                    @Override
                    public org.thymeleaf.web.IWebSession getSession() {
                        return new org.thymeleaf.web.IWebSession() {
                            @Override
                            public boolean exists() {
                                return true;
                            }

                            @Override
                            public boolean containsAttribute(String name) {
                                return "user".equals(name);
                            }

                            @Override
                            public int getAttributeCount() {
                                return 1;
                            }

                            @Override
                            public java.util.Set<String> getAllAttributeNames() {
                                return java.util.Collections.singleton("user");
                            }

                            @Override
                            public Map<String, Object> getAttributeMap() {
                                return java.util.Collections.singletonMap("user", "alice");
                            }

                            @Override
                            public Object getAttributeValue(String name) {
                                return "user".equals(name) ? "alice" : null;
                            }

                            @Override
                            public void setAttributeValue(String name, Object value) {
                            }

                            @Override
                            public void removeAttribute(String name) {
                            }
                        };
                    }
                };
            }
        };
    }

    private io.springperf.web.view.WebExchangeProvider layeredProvider() {
        return new io.springperf.web.view.WebExchangeProvider() {
            @Override
            public boolean supports(WebServerHttpRequest request) {
                return true;
            }

            @Override
            public IWebExchange createExchange(WebServerHttpRequest r, WebServerHttpResponse p) {
                io.springperf.web.view.exchange.PerfWebExchange exchange =
                        new io.springperf.web.view.exchange.PerfWebExchange(r, p) {
                            @Override
                            public IWebSession getSession() {
                                return new IWebSession() {
                                    private final Map<String, Object> attrs = Map.of(
                                            "user", "sessUser",
                                            "nullable", "sessNullable",
                                            "sessionOnly", "sessOnly");

                                    @Override
                                    public boolean exists() {
                                        return true;
                                    }

                                    @Override
                                    public boolean containsAttribute(String name) {
                                        return attrs.containsKey(name);
                                    }

                                    @Override
                                    public int getAttributeCount() {
                                        return attrs.size();
                                    }

                                    @Override
                                    public java.util.Set<String> getAllAttributeNames() {
                                        return attrs.keySet();
                                    }

                                    @Override
                                    public Map<String, Object> getAttributeMap() {
                                        return attrs;
                                    }

                                    @Override
                                    public Object getAttributeValue(String name) {
                                        return attrs.get(name);
                                    }

                                    @Override
                                    public void setAttributeValue(String name, Object value) {
                                    }

                                    @Override
                                    public void removeAttribute(String name) {
                                    }
                                };
                            }
                        };
                exchange.setAttributeValue("name", "delegateName");
                exchange.setAttributeValue("delegateOnly", "deleg");
                return exchange;
            }
        };
    }

    @Test
    void application_attributesAndResources() throws Exception {
        ThymeleafWebContext ctx = buildContext(new HashMap<>());
        IWebApplication application = ctx.getExchange().getApplication();
        Field attrsField = io.springperf.web.view.exchange.PerfWebApplication.class.getDeclaredField("attrs");
        attrsField.setAccessible(true);
        assertNull(attrsField.get(application), "未写入时不应提前创建属性 Map");
        assertEquals(0, application.getAttributeCount());
        assertTrue(application.getAllAttributeNames().isEmpty());

        application.setAttributeValue("app", "x");
        assertNotNull(attrsField.get(application), "首次写入后才创建属性 Map");
        assertTrue(application.containsAttribute("app"));
        assertEquals("x", application.getAttributeValue("app"));
        assertEquals(1, application.getAttributeCount());
        assertTrue(application.getAllAttributeNames().contains("app"));
        assertTrue(application.getAttributeMap().containsKey("app"));
        application.removeAttribute("app");
        assertFalse(application.containsAttribute("app"));

        // templates/hello.html 在测试 classpath 存在
        assertTrue(application.resourceExists("templates/hello.html"));
        assertNotNull(application.getResourceAsStream("templates/hello.html"));
    }
}
