package io.springperf.webtest;

import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

public class ViewRenderTest extends BaseE2ETest {

    /** 带内存 CookieJar 的客户端：flash 存在 session 中，重定向链必须携带 JSESSIONID。 */
    private final OkHttpClient sessionClient = new OkHttpClient.Builder().connectTimeout(Duration.ofSeconds(3))
            .readTimeout(Duration.ofSeconds(10)).writeTimeout(Duration.ofSeconds(10)).cookieJar(new InMemoryCookieJar())
            .build();

    @Test
    void helloView_shouldRenderThymeleafTemplate() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/hello?name=TestUser"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("Hello TestUser!"),
                    "Response should contain rendered message, got: " + body);
            assertTrue(body.contains("<h1>"),
                    "Response should be HTML, got: " + body);
            String contentType = resp.header("Content-Type");
            assertNotNull(contentType, "Content-Type header should be present");
            assertTrue(contentType.contains("text/html"),
                    "Content-Type should be text/html, got: " + contentType);
        }
    }

    @Test
    void helloView_defaultName() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/hello"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("Hello World!"),
                    "Response should contain default name, got: " + body);
        }
    }

    @Test
    void redirectView_shouldReturn302() throws Exception {
        okhttp3.OkHttpClient noRedirectClient = CLIENT.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
        Request req = new Request.Builder()
                .url(url("/api/view/redirect"))
                .get()
                .build();
        try (Response resp = noRedirectClient.newCall(req).execute()) {
            assertEquals(302, resp.code());
            String location = resp.header("Location");
            assertNotNull(location, "Location header should be present");
            assertTrue(location.contains("hello?name=redirected"),
                    "Location should contain redirected URL, got: " + location);
        }
    }

    @Test
    void redirectView_uriTemplateExpandsPathVariable() throws Exception {
        okhttp3.OkHttpClient noRedirectClient = CLIENT.newBuilder().followRedirects(false).followSslRedirects(false)
                .build();
        Request req = new Request.Builder().url(url("/api/view/redirect-template/42")).get().build();
        try (Response resp = noRedirectClient.newCall(req).execute()) {
            assertEquals(302, resp.code());
            String location = resp.header("Location");
            assertNotNull(location, "Location header should be present");
            assertTrue(location.contains("hello/42"), "模板变量应展开到路径，got: " + location);
            assertFalse(location.contains("id="), "已展开的变量不应再作为 query 出现，got: " + location);
            assertTrue(location.contains("q=kept"), "未消费的 model 属性仍应进入 query，got: " + location);
        }
    }

    @Test
    void forwardView_rendersTargetWithModelExposedAsRequestAttribute() throws Exception {
        Request req = new Request.Builder().url(url("/api/view/forward")).get().build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("request-attr=Forwarded"),
                    "forward 目标的 Servlet request attribute 应含原 model，got: " + body);
            String contentType = resp.header("Content-Type");
            assertNotNull(contentType, "forward 目标应正常设置 Content-Type");
            assertTrue(contentType.contains("text/html"), "forward 目标 Content-Type 应为 HTML, got: " + contentType);
        }
    }

    @Test
    void configureViewResolvers_bridgedSpringViewResolver() throws Exception {
        Request req = new Request.Builder().url(url("/api/view/spring-view-bridge")).get().build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            assertTrue(resp.body().string().contains("spring-view-bridge-ok"),
                    "configureViewResolvers 注册的 Spring ViewResolver 应参与视图解析");
        }
    }

    @Test
    void redirectAttributes_flashSurvivesRedirectAndIsNotInQuery() throws Exception {
        // 不自动跟随，先确认 302 Location 只有普通属性、没有 flash
        OkHttpClient noRedirect = sessionClient.newBuilder().followRedirects(false).followSslRedirects(false).build();
        Request setReq = new Request.Builder().url(url("/api/view/flash-set")).get().build();
        String location;
        try (Response resp = noRedirect.newCall(setReq).execute()) {
            assertEquals(302, resp.code());
            location = resp.header("Location");
            assertNotNull(location);
            assertTrue(location.contains("ordinary=in-query"), "普通属性应进入 query，got: " + location);
            assertFalse(location.contains("flashMessage"), "flash 属性不得进入 query，got: " + location);
        }
        String targetUrl = url(location.startsWith("/") ? location : "/" + location);
        // 跟随重定向：flash 从 session 恢复一次，同时普通属性从 query 进入 model
        try (Response resp = sessionClient.newCall(new Request.Builder().url(targetUrl).get().build()).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains(">survived-redirect<"), "flash 应在重定向目标可见，got: " + body);
            assertTrue(body.contains(">in-query<"), "普通属性应经 query 进入目标 model，got: " + body);
        }
        // 再次请求同一路径：flash 已被一次性消费，不再出现
        try (Response resp = sessionClient.newCall(new Request.Builder().url(targetUrl).get().build()).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertFalse(body.contains("survived-redirect"), "flash 应在一次消费后清除，got: " + body);
        }
    }

    @Test
    void redirectAttributes_postRedirectGet_flashSurvivesRedirect() throws Exception {
        OkHttpClient noRedirect = sessionClient.newBuilder().followRedirects(false).followSslRedirects(false).build();
        Request post = new Request.Builder().url(url("/api/view/flash-post"))
                .post(RequestBody.create(new byte[0], null)).build();
        String location;
        try (Response resp = noRedirect.newCall(post).execute()) {
            assertEquals(302, resp.code());
            location = resp.header("Location");
            assertNotNull(location);
            assertTrue(location.contains("ordinary=from-post"), "普通属性应进入 query，got: " + location);
            assertFalse(location.contains("flashMessage"), "flash 属性不得进入 query，got: " + location);
        }
        String targetUrl = url(location.startsWith("/") ? location : "/" + location);
        try (Response resp = sessionClient.newCall(new Request.Builder().url(targetUrl).get().build()).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("posted-redirect"), "POST→redirect→GET 应恢复 flash，got: " + body);
            assertTrue(body.contains("from-post"), "普通属性应经 query 恢复，got: " + body);
        }
        try (Response resp = sessionClient.newCall(new Request.Builder().url(targetUrl).get().build()).execute()) {
            assertEquals(200, resp.code());
            assertFalse(resp.body().string().contains("posted-redirect"), "flash 应一次性消费");
        }
    }

    @Test
    void redirectAttributes_modelAndView_flashSurvivesRedirect() throws Exception {
        OkHttpClient noRedirect = sessionClient.newBuilder().followRedirects(false).followSslRedirects(false).build();
        Request setReq = new Request.Builder().url(url("/api/view/flash-mav")).get().build();
        String location;
        try (Response resp = noRedirect.newCall(setReq).execute()) {
            assertEquals(302, resp.code());
            location = resp.header("Location");
            assertNotNull(location);
            assertTrue(location.contains("ordinary=from-mav"), "ModelAndView 路径普通属性应进入 query，got: " + location);
            assertFalse(location.contains("flashMessage"), "flash 属性不得进入 query，got: " + location);
        }
        String targetUrl = url(location.startsWith("/") ? location : "/" + location);
        try (Response resp = sessionClient.newCall(new Request.Builder().url(targetUrl).get().build()).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("mav-redirect"), "ModelAndView 路径的 flash 应跨重定向可见，got: " + body);
            assertTrue(body.contains("from-mav"), "普通属性应经 query 恢复，got: " + body);
        }
    }

    @Test
    void redirectAttributes_asyncRedirect_flashSurvivesDispatch() throws Exception {
        OkHttpClient noRedirect = sessionClient.newBuilder().followRedirects(false).followSslRedirects(false).build();
        Request setReq = new Request.Builder().url(url("/api/view/flash-async")).get().build();
        String location;
        try (Response resp = noRedirect.newCall(setReq).execute()) {
            assertEquals(302, resp.code(), "异步结果返回 redirect 视图名必须解析为 302，而非当文本输出 200");
            location = resp.header("Location");
            assertNotNull(location);
            assertTrue(location.contains("ordinary=from-async"), "异步结果 redirect 的普通属性应进入 query，got: " + location);
            assertFalse(location.contains("flashMessage"), "异步结果 redirect 的 flash 不得进入 query，got: " + location);
        }
        String targetUrl = url(location.startsWith("/") ? location : "/" + location);
        try (Response resp = sessionClient.newCall(new Request.Builder().url(targetUrl).get().build()).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("async-redirect"), "异步结果 redirect 的 flash 应跨重定向可见，got: " + body);
            assertTrue(body.contains("from-async"), "普通属性应经 query 恢复，got: " + body);
        }
    }

    @Test
    void contentNegotiation_acceptJson_selectsJsonView() throws Exception {
        Request req = new Request.Builder().url(url("/api/view/negotiated")).header("Accept", "application/json").get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            assertTrue(resp.body().string().contains("\"mode\":\"json\""),
                    "Accept: application/json 应选择 negotiated.json 视图");
            assertTrue(resp.header("Content-Type").contains("application/json"), "协商命中的视图应返回 application/json");
        }
    }

    @Test
    void contentNegotiation_browserAcceptWithWildcard_fallsBackToHtmlView() throws Exception {
        Request req = new Request.Builder().url(url("/api/view/negotiated"))
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,*/*;q=0.8").get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            assertTrue(resp.body().string().contains("\"mode\":\"html\""), "浏览器 Accept 中的 */* 不得把普通页面协商成 json");
            assertTrue(resp.header("Content-Type").contains("text/html"));
        }
    }

    @Test
    void contentNegotiation_acceptJsonWithZeroQuality_fallsBackToHtmlView() throws Exception {
        Request req = new Request.Builder().url(url("/api/view/negotiated"))
                .header("Accept", "application/json;q=0,text/html").get().build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            assertTrue(resp.body().string().contains("\"mode\":\"html\""), "q=0 明确拒绝 json，应回退 html");
            assertTrue(resp.header("Content-Type").contains("text/html"));
        }
    }

    @Test
    void contentNegotiation_noAccept_fallsBackToHtmlView() throws Exception {
        Request req = new Request.Builder().url(url("/api/view/negotiated")).get().build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            assertTrue(resp.body().string().contains("\"mode\":\"html\""), "无 Accept 时应回退原始视图名");
            assertTrue(resp.header("Content-Type").contains("text/html"));
        }
    }

    @Test
    void modelAndView_shouldRenderThymeleafTemplate() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/mav?name=MVTest"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("Hello from ModelAndView MVTest!"),
                    "Response should contain ModelAndView message, got: " + body);
        }
    }

    @Test
    void modelAttribute_shouldMergeIntoModel() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/model-attr?name=Alice&age=30"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("bound Alice/30"),
                    "Response should contain bound @ModelAttribute data, got: " + body);
        }
    }

    @Test
    void controllerAdviceModelAttribute_shouldPopulateModel() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/advice"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("app=SpringPerfWeb, title=Perf View Test"),
                    "Response should contain @ControllerAdvice @ModelAttribute data, got: " + body);
        }
    }

    @Test
    void beetlView_shouldRenderBeetlTemplate() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/hello-beetl?name=BeetlUser"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("Hello from Beetl BeetlUser!"),
                    "Response should contain Beetl rendered message, got: " + body);
        }
    }

    @Test
    void freemarkerView_shouldRenderFreemarkerTemplate() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/hello-ftl?name=FtlUser"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("Hello from FreeMarker FtlUser!"),
                    "Response should contain FreeMarker rendered message, got: " + body);
        }
    }

    @Test
    void pathVariable_shouldInjectIntoModel() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/hello-path/PathUser"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("Path User: <span>PathUser</span>"),
                    "Response should contain path variable injected into model, got: " + body);
        }
    }

    @Test
    void bindingResult_shouldInjectIntoModel() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/binding"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("HasErrors: <span>true</span>"),
                    "BindingResult should be auto-merged into model, got: " + body);
        }
    }

    @Test
    void localModelAttribute_shouldPopulateModel() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/local"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("localKey=localValue"),
                    "Local @ModelAttribute method should populate model, got: " + body);
        }
    }

    @Test
    void exceptionHandler_shouldReturnViewName() throws Exception {
        Request req = new Request.Builder()
                .url(url("/api/view/boom"))
                .get()
                .build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(200, resp.code());
            String body = resp.body().string();
            assertTrue(body.contains("handled: boom"),
                    "Exception handler should render error view, got: " + body);
        }
    }

    @Test
    void renderFailure_returns500WithoutPartialHtml() throws Exception {
        Request req = new Request.Builder().url(url("/api/view/render-boom")).get().build();
        try (Response resp = CLIENT.newCall(req).execute()) {
            assertEquals(500, resp.code(), "渲染中途抛异常必须落到 500，不能返回 200 加半截页面");
            String body = resp.body().string();
            assertFalse(body.contains("RENDER-BOOM-PARTIAL"), "半截 HTML 必须被丢弃，实际: " + body);
        }
    }

    /** 测试用内存 CookieJar，仅保留 host 匹配的会话 Cookie。 */
    private static final class InMemoryCookieJar implements CookieJar {
        private final Map<String, List<Cookie>> store = new ConcurrentHashMap<>();

        @Override
        public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
            store.put(url.host(), new ArrayList<>(cookies));
        }

        @Override
        public List<Cookie> loadForRequest(HttpUrl url) {
            return store.getOrDefault(url.host(), new ArrayList<>());
        }
    }
}
