package io.springperf.web.view;

import io.springperf.web.context.ApplicationProperties;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.mapping.route.PathPatternRouter;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RedirectViewTest {

    private WebServerHttpRequest mockReq(String contextPath) {
        return mockReq(contextPath, null);
    }

    private WebServerHttpRequest mockReq(String contextPath, String allowedHosts) {
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebContext wc = mock(WebContext.class);
        ApplicationProperties props = mock(ApplicationProperties.class);
        when(props.get(ViewProperties.REDIRECT_HOSTS, null)).thenReturn(allowedHosts);
        when(wc.getContextPath()).thenReturn(contextPath);
        when(wc.getProps()).thenReturn(props);
        when(req.getWebContext()).thenReturn(wc);
        return req;
    }

    private WebServerHttpResponse mockResp() {
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(resp.getHeaders()).thenReturn(headers);
        return resp;
    }

    @Test
    void render_absoluteHttpUrl_usesAsIs() throws Exception {
        RedirectView view = new RedirectView("http://external.com/path");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("/ctx"), resp);
        verify(resp).setStatusCode(HttpStatus.FOUND);
        assertEquals("http://external.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_absoluteHttpsUrl_usesAsIs() throws Exception {
        RedirectView view = new RedirectView("https://external.com/path");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("/ctx"), resp);
        assertEquals("https://external.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_rootPath_prependsContextPath() throws Exception {
        RedirectView view = new RedirectView("/home");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("/app"), resp);
        assertEquals("/app/home", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_emptyContextPath_noDoubleSlash() throws Exception {
        // WebContext 默认 contextPath 经 formatPath("/") 归一化为 ""，此处验证空 contextPath 不产生 // 前缀
        RedirectView view = new RedirectView("/home");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq(""), resp);
        assertEquals("/home", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_relativeUrl_prependsContextPathWithSlash() throws Exception {
        RedirectView view = new RedirectView("home");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("/app"), resp);
        assertEquals("/app/home", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_nullModel_noQueryString() throws Exception {
        RedirectView view = new RedirectView("/home");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq(""), resp);
        assertEquals("/home", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_emptyModel_noQueryString() throws Exception {
        RedirectView view = new RedirectView("/home");
        WebServerHttpResponse resp = mockResp();
        view.render(new LinkedHashMap<>(), mockReq(""), resp);
        assertEquals("/home", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_modelSimpleTypes_buildsQueryString() throws Exception {
        RedirectView view = new RedirectView("/search");
        WebServerHttpResponse resp = mockResp();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("q", "hello world");
        model.put("page", 2);
        model.put("flag", true);
        view.render(model, mockReq(""), resp);
        assertEquals("/search?q=hello%20world&page=2&flag=true", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_modelNullValue_skipped() throws Exception {
        RedirectView view = new RedirectView("/x");
        WebServerHttpResponse resp = mockResp();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("a", null);
        model.put("b", "1");
        view.render(model, mockReq(""), resp);
        assertEquals("/x?b=1", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_modelNonScalarValue_serializedAsToString() throws Exception {
        // 只有 null 会被跳过：redirect 的 query 由 model 全量派生，静默丢弃非标量值会让调用方难以定位
        RedirectView view = new RedirectView("/x");
        WebServerHttpResponse resp = mockResp();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("amount", new java.math.BigDecimal("10.50"));
        model.put("missing", null);
        view.render(model, mockReq(""), resp);
        assertEquals("/x?amount=10.50", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_modelSpecialChars_urlEncoded() throws Exception {
        RedirectView view = new RedirectView("/x");
        WebServerHttpResponse resp = mockResp();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("k e y", "v&a=b/c");
        view.render(model, mockReq(""), resp);
        // QUERY_PARAM 编码：& 与 = 必须转义（否则值会被拆成新参数），/ 与 ? 属于查询字符集内不转义
        assertEquals("/x?k%20e%20y=v%26a%3Db/c", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_modelPrimitiveInt_encoded() throws Exception {
        RedirectView view = new RedirectView("/x");
        WebServerHttpResponse resp = mockResp();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("i", 42);
        view.render(model, mockReq(""), resp);
        assertEquals("/x?i=42", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_custom3xxStatus_isPreserved() throws Exception {
        RedirectView view = new RedirectView("/home", HttpStatus.MOVED_PERMANENTLY);
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq(""), resp);
        verify(resp).setStatusCode(HttpStatus.MOVED_PERMANENTLY);
        verify(resp, never()).setStatusCode(HttpStatus.FOUND);
    }

    @Test
    void render_nullStatus_fallsBackTo302() throws Exception {
        RedirectView view = new RedirectView("/home", null);
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq(""), resp);
        verify(resp).setStatusCode(HttpStatus.FOUND);
    }

    // ==================== 外部目标与 host 白名单 ====================

    @Test
    void render_protocolRelativeUrl_usesAsIs() throws Exception {
        RedirectView view = new RedirectView("//external.com/path");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("/app"), resp);
        assertEquals("//external.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION),
                "协议相对 URL 是外部目标，不应拼 context-path");
    }

    @Test
    void render_allowedExternalHost_passes() throws Exception {
        RedirectView view = new RedirectView("https://Partner.example.com/path");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("", "partner.example.com, self.example.com"), resp);
        assertEquals("https://Partner.example.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_disallowedExternalHost_throws() {
        RedirectView view = new RedirectView("http://evil.com/path");
        WebServerHttpResponse resp = mockResp();
        WebServerHttpRequest req = mockReq("", "trusted.example.com");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> view.render(null, req, resp));
        assertTrue(ex.getMessage().contains(ViewProperties.REDIRECT_HOSTS));
    }

    @Test
    void render_disallowedProtocolRelativeHost_throws() {
        RedirectView view = new RedirectView("//evil.com/path");
        WebServerHttpResponse resp = mockResp();
        WebServerHttpRequest req = mockReq("", "trusted.example.com");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> view.render(null, req, resp),
                "//host 也必须受白名单约束");
        assertTrue(ex.getMessage().contains(ViewProperties.REDIRECT_HOSTS), "必须是白名单拒绝，而不是别的 IAE: " + ex.getMessage());
    }

    @Test
    void render_userInfoBypass_isRejected() {
        // userinfo 不是 host：trusted.example.com@evil.com 的真实 host 是 evil.com
        RedirectView view = new RedirectView("https://trusted.example.com@evil.com/path");
        WebServerHttpResponse resp = mockResp();
        WebServerHttpRequest req = mockReq("", "trusted.example.com");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> view.render(null, req, resp));
        assertTrue(ex.getMessage().contains(ViewProperties.REDIRECT_HOSTS), "必须是白名单拒绝，而不是别的 IAE: " + ex.getMessage());
    }

    @Test
    void render_malformedExternalUrl_isRejected() {
        // 畸形 URL 解析失败时也必须拒绝，不能让白名单被绕过
        RedirectView view = new RedirectView("http://[invalid/path");
        WebServerHttpResponse resp = mockResp();
        WebServerHttpRequest req = mockReq("", "trusted.example.com");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> view.render(null, req, resp));
        assertTrue(ex.getMessage().contains(ViewProperties.REDIRECT_HOSTS),
                "必须是白名单拒绝，而不是 URI 解析异常直接冒泡: " + ex.getMessage());
    }

    @Test
    void render_internalPath_ignoresHostWhitelist() throws Exception {
        RedirectView view = new RedirectView("/home");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("/app", "trusted.example.com"), resp);
        assertEquals("/app/home", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    // ==================== 白名单解析缓存 ====================

    @Test
    void render_repeatedWhitelist_reusesParsedHosts() throws Exception {
        // 同一配置串连续渲染：第二次起走缓存，结果必须与首次一致
        RedirectView view = new RedirectView("https://partner.example.com/path");
        for (int i = 0; i < 3; i++) {
            WebServerHttpResponse resp = mockResp();
            view.render(null, mockReq("", "partner.example.com, self.example.com"), resp);
            assertEquals("https://partner.example.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
        }
    }

    @Test
    void render_whitelistChangedBetweenRequests_newValueTakesEffect() {
        // 以配置串为缓存键，配置热更新后必须按新值判定，不能被上一次的解析结果固化
        RedirectView allowed = new RedirectView("https://a.example.com/path");
        RedirectView other = new RedirectView("https://b.example.com/path");

        assertDoesNotThrow(() -> allowed.render(null, mockReq("", "a.example.com"), mockResp()));
        assertThrows(IllegalArgumentException.class, () -> other.render(null, mockReq("", "a.example.com"), mockResp()),
                "b.example.com 不在原白名单内，必须拒绝");
        assertDoesNotThrow(() -> other.render(null, mockReq("", "b.example.com"), mockResp()),
                "换成 b.example.com 白名单后必须立即放行");
    }

    @Test
    void render_blankWhitelist_treatedAsUnconfigured() throws Exception {
        RedirectView view = new RedirectView("https://any.example.com/path");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("", "   "), resp);
        assertEquals("https://any.example.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION),
                "全空白配置等价于未配置，不限制外部目标");
    }

    @Test
    void render_whitelistOnlySeparators_treatedAsUnconfigured() throws Exception {
        RedirectView view = new RedirectView("https://any.example.com/path");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("", ",,"), resp);
        assertEquals("https://any.example.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_whitelistWithSpacesAndMixedCase_normalized() throws Exception {
        RedirectView view = new RedirectView("https://Partner.Example.com/path");
        WebServerHttpResponse resp = mockResp();
        view.render(null, mockReq("", "  PARTNER.example.COM , self.example.com  "), resp);
        assertEquals("https://Partner.Example.com/path", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_whitespaceAboveAsciiSpace_isNotTreatedAsUnconfigured() {
        // 判定范围与 String.trim 一致（<= U+0020 才算空白）。'\u2003' 属于配置了一个不可能匹配的 host，
        // 结果必须是「拒绝」而不是「当作未配置放行」——失败方向要朝安全的一侧关。
        RedirectView view = new RedirectView("https://any.example.com/path");
        assertThrows(IllegalArgumentException.class, () -> view.render(null, mockReq("", "\u2003"), mockResp()));
    }

    // ==================== fragment 与 query 拼接 ====================

    @Test
    void render_fragmentTarget_appendsQueryBeforeFragment() throws Exception {
        RedirectView view = new RedirectView("/page#section");
        WebServerHttpResponse resp = mockResp();
        view.render(java.util.Collections.singletonMap("a", "1"), mockReq(""), resp);
        assertEquals("/page?a=1#section", resp.getHeaders().getFirst(HttpHeaders.LOCATION),
                "query 必须在 fragment 之前，否则浏览器不会把参数发给服务器");
    }

    @Test
    void render_fragmentContainingQuestionMark_doesNotTreatAsExistingQuery() throws Exception {
        // fragment 里的 '?' 不是 query 分隔符；拼 model 参数时仍应使用 '?'
        RedirectView view = new RedirectView("/page#frag?x=1");
        WebServerHttpResponse resp = mockResp();
        view.render(java.util.Collections.singletonMap("a", "1"), mockReq(""), resp);
        assertEquals("/page?a=1#frag?x=1", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_existingQueryWithFragment_appendsWithAmpersandBeforeFragment() throws Exception {
        RedirectView view = new RedirectView("/page?q=0#section");
        WebServerHttpResponse resp = mockResp();
        view.render(java.util.Collections.singletonMap("a", "1"), mockReq(""), resp);
        assertEquals("/page?q=0&a=1#section", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    // ==================== URI 模板变量展开 ====================

    @Test
    void render_uriTemplateFromModel_expandsAndDoesNotRepeatInQuery() throws Exception {
        RedirectView view = new RedirectView("/orders/{id}");
        WebServerHttpResponse resp = mockResp();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("id", 42L);
        model.put("q", "hello world");
        view.render(model, mockReq(""), resp);
        assertEquals("/orders/42?q=hello%20world", resp.getHeaders().getFirst(HttpHeaders.LOCATION),
                "已用于展开的变量不能再以 query 形式重复出现");
    }

    @Test
    void render_uriTemplateValue_isPathSegmentEncoded() throws Exception {
        RedirectView view = new RedirectView("/orders/{id}");
        WebServerHttpResponse resp = mockResp();
        view.render(java.util.Collections.singletonMap("id", "a/b c"), mockReq(""), resp);
        assertEquals("/orders/a%2Fb%20c", resp.getHeaders().getFirst(HttpHeaders.LOCATION),
                "路径变量必须按 path segment 编码，不能把 / 当成新路径段");
    }

    @Test
    void render_uriTemplateInQuery_isQueryParamEncoded() throws Exception {
        RedirectView view = new RedirectView("/search?q={q}");
        WebServerHttpResponse resp = mockResp();
        view.render(java.util.Collections.singletonMap("q", "a&b=c d"), mockReq(""), resp);

        assertEquals("/search?q=a%26b%3Dc%20d", resp.getHeaders().getFirst(HttpHeaders.LOCATION),
                "query 位置的变量必须按 QUERY_PARAM 编码，& 与 = 不能被当成参数分隔符");
    }

    @Test
    void render_uriTemplateFromPathVariable_whenModelHasNoValue() throws Exception {
        RedirectView view = new RedirectView("/orders/{id}");
        WebServerHttpRequest req = mockReq("");
        RequestContext ctx = mock(RequestContext.class);
        when(ctx.getAttribute(PathPatternRouter.URI_VARIABLE_MAP_ATTRIBUTE)).thenReturn(java.util.Collections.singletonMap("id", "77"));
        when(req.getRequestContext()).thenReturn(ctx);
        WebServerHttpResponse resp = mockResp();
        view.render(null, req, resp);
        assertEquals("/orders/77", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_uriTemplateUnknownVariable_isLeftAsIs() throws Exception {
        RedirectView view = new RedirectView("/orders/{missing}");
        WebServerHttpResponse resp = mockResp();
        view.render(java.util.Collections.singletonMap("q", "1"), mockReq(""), resp);
        assertEquals("/orders/{missing}?q=1", resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    @Test
    void render_uriTemplateExternalHost_isCheckedAfterExpansion() {
        RedirectView view = new RedirectView("https://{host}/path");
        WebServerHttpRequest req = mockReq("", "trusted.example.com");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> view.render(java.util.Collections.singletonMap("host", "evil.com"), req, mockResp()));
        assertTrue(ex.getMessage().contains(ViewProperties.REDIRECT_HOSTS), "展开后的 host 也必须过白名单，不能让模板变量绕过校验");
    }

    @Test
    void render_uriTemplateWithIllegalChars_isNotTreatedAsVariable() throws Exception {
        // 变量名限定 URI 模板合法字符：含空格的花括号是字面量，不能被当成模型键去展开成路径段
        RedirectView view = new RedirectView("/orders/{a b}");
        WebServerHttpRequest req = mockReq("");
        WebServerHttpResponse resp = mockResp();
        // 用 LinkedHashMap 固定 query 参数顺序；Map.of 的迭代顺序随 JVM 随机化，不能用于断言顺序
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("a b", "literal");
        model.put("id", "42");
        view.render(model, req, resp);
        assertEquals("/orders/{a b}?a%20b=literal&id=42", resp.getHeaders().getFirst(HttpHeaders.LOCATION),
                "花括号原样保留；未展开的模型属性照常作为 query 参数输出");
    }
}
