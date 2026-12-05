package io.springperf.web.support.mvc.flash;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.model.ModelContext;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.PerfHttpServletRequest;
import io.springperf.web.support.servlet.PerfHttpServletResponse;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.ui.ModelMap;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.FlashMap;
import org.springframework.web.servlet.support.RequestContextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class FlashMapSupportTest {

    private final Map<String, Object> sessionAttrs = new HashMap<>();
    private WebContext webContext;
    private HttpSession lastSessionMock;

    @BeforeEach
    void setUp() {
        webContext = mock(WebContext.class);
        when(webContext.getContextPath()).thenReturn("/ctx");
    }

    /**
     * 每次都返回新的 session mock（同一 sessionId、共享底层属性表）：与生产一致——框架的 PerfHttpSession 是每请求新建的包装对象， 共享状态在 session 数据里。共用同一个 mock
     * 会让「锁住 session 实例」的错误实现也能通过并发用例。
     */
    private HttpSession newSessionMock() {
        HttpSession mockSession = mock(HttpSession.class);
        when(mockSession.getId()).thenReturn("s1");
        when(mockSession.getAttribute(anyString()))
                .thenAnswer(inv -> sessionAttrs.get(inv.getArgument(0, String.class)));
        doAnswer(inv -> {
            sessionAttrs.put(inv.getArgument(0, String.class), inv.getArgument(1));
            return null;
        }).when(mockSession).setAttribute(anyString(), any());
        doAnswer(inv -> {
            sessionAttrs.remove(inv.getArgument(0, String.class));
            return null;
        }).when(mockSession).removeAttribute(anyString());
        return mockSession;
    }

    private WebServerHttpRequest newRequest(String path) {
        return newRequest(path, null);
    }

    private WebServerHttpRequest newRequest(String path, MultiValueMap<String, String> params) {
        RequestContext context = mock(RequestContext.class);
        Map<RequestAttribute<?>, Object> attributes = new HashMap<>();
        doAnswer(inv -> attributes.get(inv.getArgument(0))).when(context).getAttribute(any(RequestAttribute.class));
        doAnswer(inv -> {
            attributes.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(context).setAttribute(any(RequestAttribute.class), any());

        WebServerHttpRequest request = mock(WebServerHttpRequest.class);
        when(request.getRequestContext()).thenReturn(context);
        when(request.getPath()).thenReturn(path);
        when(request.getWebContext()).thenReturn(webContext);
        if (params != null) {
            when(request.getParameterMap()).thenReturn(params);
        }

        // 每请求独立的 servlet 包装 + session 包装（生产语义）
        HttpSession perRequestSession = newSessionMock();
        lastSessionMock = perRequestSession;
        HttpServletRequest perRequestServlet = mock(HttpServletRequest.class);
        when(perRequestServlet.getSession(true)).thenReturn(perRequestSession);
        when(perRequestServlet.getSession(false)).thenReturn(perRequestSession);

        ServletAdapterContext adapter = mock(ServletAdapterContext.class);
        when(adapter.getRequest()).thenReturn(perRequestServlet);
        ServletAttribute.setAdapterContext(context, adapter);
        return request;
    }

    private WebServerHttpResponse newResponse() {
        return mock(WebServerHttpResponse.class);
    }

    private void saveFlash(WebServerHttpRequest request, String location) {
        WebServerHttpResponse response = newResponse();
        when(response.getHeaders()).thenReturn(new HttpHeaders());
        when(response.getStatus()).thenReturn(HttpStatus.FOUND);
        FlashMapSupport.getOrCreate(request).addFlashAttribute("msg", "hello");
        response.getHeaders().set(HttpHeaders.LOCATION, location);
        FlashMapSupport.saveOutputFlashMap(request, response);
    }

    /** 直接放入一条 flash（可带 targetRequestParams），用于多条匹配的排序用例。 */
    private void storeFlash(String targetPath, String key, String value, Map<String, String> targetParams) {
        FlashMap flash = new FlashMap();
        flash.put(key, value);
        flash.setTargetPath(targetPath);
        flash.setExpirationTime(System.currentTimeMillis() + 60_000L);
        if (targetParams != null) {
            targetParams.forEach(flash::addTargetRequestParam);
        }
        @SuppressWarnings("unchecked")
        List<FlashMap> pending = (List<FlashMap>) sessionAttrs.computeIfAbsent(FlashMapSupport.SESSION_FLASH_MAP_KEY,
                unused -> new ArrayList<>());
        pending.add(flash);
    }

    private static MultiValueMap<String, String> params(String name, String value) {
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add(name, value);
        return params;
    }

    @Test
    void saveThenRetrieve_consumesFlashOnce() {
        saveFlash(newRequest("/source"), "/ctx/show?x=1");
        assertNotNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY));

        // Location 的 query 会成为 targetRequestParams，跟随重定向的请求必须带上同样的参数
        WebServerHttpRequest target = newRequest("/show", params("x", "1"));
        FlashMapSupport.retrieveInputFlashMap(target, newResponse());
        ModelMap model = ModelContext.get(target);
        assertNotNull(model);
        assertEquals("hello", model.get("msg"));
        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "消费后应清除 session 中的 flash 列表");
    }

    @Test
    void saveThenRetrieve_absoluteLocationWithSessionIdAndFragment_matchesTargetPath() {
        saveFlash(newRequest("/source"), "http://localhost:8080/ctx/show;jsessionid=ABC?x=1#frag");

        WebServerHttpRequest target = newRequest("/show", params("x", "1"));
        FlashMapSupport.retrieveInputFlashMap(target, newResponse());
        assertEquals("hello", ModelContext.get(target).get("msg"),
                "绝对 Location 中的 jsessionid / query / fragment 不应影响目标路径匹配");
    }

    @Test
    void saveOutputFlashMap_nonRedirectStatus_doesNotSave() {
        WebServerHttpRequest source = newRequest("/source");
        FlashMapSupport.getOrCreate(source).addFlashAttribute("msg", "hello");
        WebServerHttpResponse okResponse = newResponse();
        when(okResponse.getStatus()).thenReturn(HttpStatus.OK);
        WebServerHttpResponse noStatusResponse = newResponse();
        when(noStatusResponse.getStatus()).thenReturn(null);

        FlashMapSupport.saveOutputFlashMap(source, okResponse);
        FlashMapSupport.saveOutputFlashMap(source, noStatusResponse);

        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "非 3xx 或无状态码的响应不应保存 flash，避免泄漏到无关请求");
    }

    @Test
    void saveOutputFlashMap_redirectWithoutLocation_doesNotSave() {
        WebServerHttpRequest source = newRequest("/source");
        FlashMapSupport.getOrCreate(source).addFlashAttribute("msg", "hello");
        WebServerHttpResponse response = newResponse();
        when(response.getStatus()).thenReturn(HttpStatus.FOUND);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        FlashMapSupport.saveOutputFlashMap(source, response);

        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "缺少 Location 的 redirect 响应不应保存 flash");
    }

    @Test
    void saveOutputFlashMap_recordsDecodedTargetRequestParams() {
        // RedirectView 用 encodeQueryParam 编码，保存侧必须解码才能与请求侧的 getParameterMap() 对上
        saveFlash(newRequest("/source"), "/ctx/show?tab=2&msg=hello%20world");

        @SuppressWarnings("unchecked")
        List<FlashMap> pending = (List<FlashMap>) sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY);
        assertNotNull(pending);
        assertEquals(java.util.Collections.singletonList("2"), pending.get(0).getTargetRequestParams().get("tab"));
        assertEquals(java.util.Collections.singletonList("hello world"), pending.get(0).getTargetRequestParams().get("msg"));
    }

    @Test
    void saveOutputFlashMap_fragmentQuestionMark_isNotTargetRequestParam() {
        // /show#sec?x=1 中的 x=1 属于 fragment，不会发给服务器；不能写进 targetRequestParams
        saveFlash(newRequest("/source"), "/ctx/show#sec?x=1");

        @SuppressWarnings("unchecked")
        List<FlashMap> pending = (List<FlashMap>) sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY);
        assertNotNull(pending);
        assertTrue(pending.get(0).getTargetRequestParams().isEmpty(), "fragment 内的 '?' 不得被当作 query 起点，否则 flash 永远匹配不上");

        // 真实请求不带 x 参数，flash 仍应可见
        WebServerHttpRequest target = newRequest("/show");
        FlashMapSupport.retrieveInputFlashMap(target, newResponse());
        assertEquals("hello", ModelContext.get(target).get("msg"));
    }

    @Test
    void saveOutputFlashMap_queryBeforeFragment_isRecorded() {
        // 真 query 在 fragment 之前时仍须记录（与上一用例互为边界）
        saveFlash(newRequest("/source"), "/ctx/show?tab=2#sec");

        @SuppressWarnings("unchecked")
        List<FlashMap> pending = (List<FlashMap>) sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY);
        assertNotNull(pending);
        assertEquals(java.util.Collections.singletonList("2"), pending.get(0).getTargetRequestParams().get("tab"), "fragment 之前的真实 query 必须记录");
    }

    @Test
    void saveOutputFlashMap_queryBeforeFragment_matchesRequestCarryingThatParam() {
        // 同时存在 query 与 fragment：query 参与匹配，fragment 不参与
        saveFlash(newRequest("/source"), "/ctx/show?tab=2#sec");

        WebServerHttpRequest matching = newRequest("/show", params("tab", "2"));
        FlashMapSupport.retrieveInputFlashMap(matching, newResponse());
        assertEquals("hello", ModelContext.get(matching).get("msg"), "带 tab=2 的真实请求应命中该 flash");
        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "命中后必须消费掉，session 中不留副本");
    }

    @Test
    void saveOutputFlashMap_queryBeforeFragment_requestWithoutThatParam_doesNotMatch() {
        // 反面对照：query 里的参数仍然生效，fragment 被忽略不等于整条 flash 变成不限参数
        saveFlash(newRequest("/source"), "/ctx/show?tab=2#sec");

        WebServerHttpRequest other = newRequest("/show", params("tab", "1"));
        FlashMapSupport.retrieveInputFlashMap(other, newResponse());
        assertNull(FlashMapSupport.getInputFlashMap(other), "tab 不匹配时不得恢复 flash");
        assertNotNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "未命中的 flash 必须留在 session 等下一次请求");
    }

    @Test
    void twoRedirectsDifferingOnlyInFragment_areTreatedAsOneTarget() {
        // fragment 对服务端不可见：只差 fragment 的两条 redirect 对应同一个请求，消费一条时另一条必须一并清掉
        saveFlash(newRequest("/source"), "/ctx/show#a");
        saveFlash(newRequest("/source"), "/ctx/show#b");

        WebServerHttpRequest target = newRequest("/show");
        FlashMapSupport.retrieveInputFlashMap(target, newResponse());
        assertEquals("hello", ModelContext.get(target).get("msg"));
        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "等价副本必须一并清理，否则残留的会成为下一次请求的幽灵消息");
    }

    @Test
    void saveThenRetrieve_sameTargetPathDifferentParams_consumesOnlyTheMatchingFlash() {
        // 同一路径的两个 tab 各自 PRG：目标参数不同的 flash 不得串到对方页面
        saveFlash(newRequest("/source"), "/ctx/show?tab=1");
        saveFlash(newRequest("/source"), "/ctx/show?tab=2");
        assertEquals(2, ((List<?>) sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY)).size());

        WebServerHttpRequest tab2 = newRequest("/show", params("tab", "2"));
        FlashMapSupport.retrieveInputFlashMap(tab2, newResponse());
        assertEquals("hello", ModelContext.get(tab2).get("msg"), "tab=2 的请求应消费 tab=2 的 flash");

        WebServerHttpRequest tab1 = newRequest("/show", params("tab", "1"));
        FlashMapSupport.retrieveInputFlashMap(tab1, newResponse());
        assertEquals("hello", ModelContext.get(tab1).get("msg"), "剩下的 tab=1 flash 应留给 tab=1 的请求");
        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY));
    }

    @Test
    void saveOutputFlashMap_writesListBackToSession() {
        WebServerHttpRequest source = newRequest("/source");
        saveFlash(source, "/ctx/show");

        // 列表是原地 add 的，必须 setAttribute 才能让会话内容版本前进（否则文件会话不落盘）
        verify(lastSessionMock).setAttribute(eq(FlashMapSupport.SESSION_FLASH_MAP_KEY), any());
    }

    @Test
    void retrieve_differentTargetPath_keepsFlashPending() {
        saveFlash(newRequest("/source"), "/ctx/other");

        FlashMapSupport.retrieveInputFlashMap(newRequest("/show"), newResponse());
        assertNotNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "目标不匹配时不应消费 flash");
    }

    @Test
    void retrieve_multipleMatches_prefersFlashWhoseTargetParamsMatch() {
        storeFlash("/show", "msg", "plain", null);
        storeFlash("/show", "msg", "tabbed", java.util.Collections.singletonMap("tab", "2"));

        WebServerHttpRequest tabbed = newRequest("/show", params("tab", "2"));
        FlashMapSupport.retrieveInputFlashMap(tabbed, newResponse());
        assertEquals("tabbed", ModelContext.get(tabbed).get("msg"), "声明了匹配参数的 flash 应优先消费");

        WebServerHttpRequest plain = newRequest("/show");
        FlashMapSupport.retrieveInputFlashMap(plain, newResponse());
        assertEquals("plain", ModelContext.get(plain).get("msg"), "参数不匹配的 flash 应保留给后续请求");
        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "两条都被消费后应清空 session 列表");
    }

    @Test
    void retrieve_duplicateMatchingFlashes_consumesEveryEquivalentCopy() {
        storeFlash("/show", "msg", "first", null);
        storeFlash("/show", "msg", "second", null);

        WebServerHttpRequest req = newRequest("/show");
        FlashMapSupport.retrieveInputFlashMap(req, newResponse());

        assertEquals("first", ModelContext.get(req).get("msg"), "重复提交的等价 flash 只暴露第一条");
        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "同目标的重复副本必须一起清除，不能成为下一次请求的幽灵消息");
    }

    @Test
    void retrieve_expiredFlash_isDiscarded() {
        FlashMap expired = new FlashMap();
        expired.put("msg", "expired");
        expired.setTargetPath("/show");
        expired.setExpirationTime(System.currentTimeMillis() - 1000L);
        @SuppressWarnings("unchecked")
        List<FlashMap> pending = (List<FlashMap>) sessionAttrs.computeIfAbsent(FlashMapSupport.SESSION_FLASH_MAP_KEY,
                unused -> new ArrayList<>());
        pending.add(expired);

        WebServerHttpRequest target = newRequest("/show");
        FlashMapSupport.retrieveInputFlashMap(target, newResponse());

        assertNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "过期 flash 应被回收并清空列表");
        assertNull(ModelContext.get(target), "过期 flash 不应注入 Model");
    }

    @Test
    void requestContextUtils_outputAndInputFlashMap_areBridged() {
        WebServerHttpRequest source = newRequest("/source");
        PerfHttpServletRequest servletRequest = mock(PerfHttpServletRequest.class);
        when(servletRequest.getWebRequest()).thenReturn(source);
        @SuppressWarnings("unchecked")
        Map<String, Object> output = (Map<String, Object>) RequestContextUtils.getOutputFlashMap(servletRequest);
        output.put("viaUtils", "saved");

        assertEquals("saved", FlashMapSupport.getOrCreate(source).getFlashAttributes().get("viaUtils"),
                "原生 getOutputFlashMap 写入必须进入框架自动保存的 live map");

        storeFlash("/show", "msg", "restored", null);
        WebServerHttpRequest target = newRequest("/show");
        FlashMapSupport.retrieveInputFlashMap(target, newResponse());
        PerfHttpServletRequest targetServlet = mock(PerfHttpServletRequest.class);
        when(targetServlet.getWebRequest()).thenReturn(target);
        assertEquals("restored", RequestContextUtils.getInputFlashMap(targetServlet).get("msg"));
    }

    @Test
    void requestContextUtils_explicitSave_clearsOutputSoPostHandleDoesNotDuplicate() {
        WebServerHttpRequest source = newRequest("/source");
        PerfHttpServletRequest servletRequest = mock(PerfHttpServletRequest.class);
        when(servletRequest.getWebRequest()).thenReturn(source);
        PerfHttpServletResponse servletResponse = mock(PerfHttpServletResponse.class);
        when(servletResponse.getResponse()).thenReturn(newResponse());

        @SuppressWarnings("unchecked")
        Map<String, Object> output = (Map<String, Object>) RequestContextUtils.getOutputFlashMap(servletRequest);
        output.put("msg", "explicit");

        RequestContextUtils.saveOutputFlashMap("/ctx/show", servletRequest, servletResponse);

        @SuppressWarnings("unchecked")
        List<FlashMap> pending = (List<FlashMap>) sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY);
        assertNotNull(pending);
        assertEquals(1, pending.size(), "显式保存应写入一条 flash");

        // 模拟 postHandle 自动保存：output 已在显式保存时清空，不应重复写入
        WebServerHttpResponse redirectResponse = newResponse();
        when(redirectResponse.getStatus()).thenReturn(HttpStatus.FOUND);
        when(redirectResponse.getHeaders()).thenReturn(new HttpHeaders());
        redirectResponse.getHeaders().set(HttpHeaders.LOCATION, "/ctx/show");
        FlashMapSupport.saveOutputFlashMap(source, redirectResponse);

        @SuppressWarnings("unchecked")
        List<FlashMap> afterPostHandle = (List<FlashMap>) sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY);
        assertEquals(1, afterPostHandle.size(), "显式保存后 postHandle 不应重复存入同一条 flash");
    }

    @Test
    void retrieve_paramsDontMatch_keepsFlashPending() {
        storeFlash("/show", "msg", "tabbed", java.util.Collections.singletonMap("tab", "2"));

        FlashMapSupport.retrieveInputFlashMap(newRequest("/show", params("tab", "1")), newResponse());
        assertNotNull(sessionAttrs.get(FlashMapSupport.SESSION_FLASH_MAP_KEY), "targetRequestParams 不匹配时不应消费");
    }

    @Test
    void concurrentRetrieve_flashConsumedOnlyOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 50; i++) {
                sessionAttrs.clear();
                saveFlash(newRequest("/source"), "/ctx/show");
                WebServerHttpRequest a = newRequest("/show");
                WebServerHttpRequest b = newRequest("/show");
                CountDownLatch gate = new CountDownLatch(1);
                CountDownLatch done = new CountDownLatch(2);
                AtomicInteger hits = new AtomicInteger();
                List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());

                for (WebServerHttpRequest request : java.util.Arrays.asList(a, b)) {
                    pool.submit(() -> {
                        try {
                            gate.await();
                            FlashMapSupport.retrieveInputFlashMap(request, newResponse());
                            ModelMap model = ModelContext.get(request);
                            if (model != null && model.containsAttribute("msg")) {
                                hits.incrementAndGet();
                            }
                        } catch (Throwable ex) {
                            errors.add(ex);
                        } finally {
                            done.countDown();
                        }
                    });
                }
                gate.countDown();
                assertTrue(done.await(5, TimeUnit.SECONDS), "并发 retrieve 未在时限内结束");
                assertTrue(errors.isEmpty(), "并发 retrieve 不应抛异常: " + errors);
                assertEquals(1, hits.get(), "同一 session 的并发请求不得重复消费同一条 flash");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
