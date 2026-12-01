package io.springperf.webtest.dynamic;

import io.springperf.webtest.BaseE2ETest;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 动态注册（{@code ServletContext#addServlet/addFilter}）的端到端验证。
 * <p>
 * {@link DynamicRegistrationInitializer} 在 {@code contextInitialized} 里登记， 请求路径证明：路由真的注册了、filter 真的进了链、
 * filter 的 init-param 真的生效。
 * </p>
 */
class DynamicRegistrationE2eTest extends BaseE2ETest {

    @Test
    void dynamicallyRegisteredServlet_isRouted() throws IOException {
        Request request = new Request.Builder().url(url("/api/dyn/hello")).build();
        try (Response response = CLIENT.newCall(request).execute()) {
            String body = response.body().string();
            assertTrue(response.isSuccessful(), "status=" + response.code() + " body=" + body);
            assertEquals("dynamic-servlet", body.trim());
        }
    }

    @Test
    void addJspFile_rendersFixedJspAtMappedUrl() throws IOException {
        Request request = new Request.Builder().url(url("/api/dyn/jsp-file")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            String body = resp.body().string();
            assertTrue(resp.isSuccessful(), "status=" + resp.code() + " body=" + body);
            assertTrue(body.contains("hello jsp"), "固定 jspFile 必须被渲染，body=" + body);
            assertTrue(body.contains("sum= 2"), "JSP 必须真的经过 Jasper 编译，body=" + body);
        }
    }

    @Test
    void dynamicallyRegisteredFilter_appliesWithInitParams() throws IOException {
        Request request = new Request.Builder().url(url("/api/dyn/hello")).build();
        try (Response response = CLIENT.newCall(request).execute()) {
            assertEquals("on", response.header("X-Dyn-Filter"),
                    "动态注册 filter 的 setInitParameter 必须经 init() 传到 filter");
        }
    }

    @Test
    void matchAfterFalse_filterRunsBeforeAppendedFilter() throws IOException {
        Request request = new Request.Builder().url(url("/api/dyn/hello")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            // addHeader 累积而非覆盖：列表同时证明「链首 filter 执行了」和「它排在链尾 filter 之前」。
            // 用 setHeader 断言最终值时，链首 filter 完全没执行也会得到同样的值。
            assertEquals(java.util.Arrays.asList("before", "after"), resp.headers("X-Chain-Trace"),
                    "isMatchAfter=false 必须插到既有链之前，且不得丢失");
        }
    }

    @Test
    void dynamicFilter_isScopedToItsUrlPattern() throws IOException {
        // 只映射了 /dyn/*：其他路径不得出现该响应头（否则等于被静默升格为全局 filter）
        Request request = new Request.Builder().url(url("/api/no-such-path")).build();
        try (Response response = CLIENT.newCall(request).execute()) {
            assertNull(response.header("X-Dyn-Filter"), "动态 filter 不应作用于 /dyn/* 之外的路径");
        }
    }

    @Test
    void forwardDispatch_runsOnlyForwardMappedFilter() throws IOException {
        Request request = new Request.Builder().url(url("/api/servlet-bridge/do-forward")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            String body = resp.body().string();
            assertTrue(resp.isSuccessful(), "status=" + resp.code() + " body=" + body);
            assertEquals("forward", resp.header("X-Forward-Filter"));
            assertNull(resp.header("X-Request-Only-Filter"));
        }
    }

    @Test
    void directRequest_runsOnlyRequestMappedFilter() throws IOException {
        Request request = new Request.Builder().url(url("/api/servlet-bridge/forward-target")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            assertEquals("request", resp.header("X-Request-Only-Filter"));
            assertNull(resp.header("X-Forward-Filter"));
        }
    }

    @Test
    void includeDispatch_runsIncludeMappedFilter() throws IOException {
        Request request = new Request.Builder().url(url("/api/servlet-bridge/do-include")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            String body = resp.body().string();
            assertTrue(resp.isSuccessful(), "status=" + resp.code() + " body=" + body);
            assertTrue(body.contains("included[inc]"), "INCLUDE 派发必须执行只映射 INCLUDE 的 filter，body=" + body);
            assertTrue(body.contains("+after-include"), "include 之后外层 body 仍应继续追加，body=" + body);
        }
    }

    @Test
    void includeMappedFilter_doesNotRunOnDirectRequest() throws IOException {
        // 反向：只映射 INCLUDE 的 filter 不得在 REQUEST 派发里执行（否则等于被静默升格为全局 filter）
        Request request = new Request.Builder().url(url("/api/servlet-bridge/include-target")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            String body = resp.body().string();
            assertEquals("included", body.trim(), "REQUEST 派发不应带上 include-only filter 的痕迹");
        }
    }

    @Test
    void asyncDispatch_runsAsyncMappedFilterAndStillWritesBody() throws IOException {
        Request request = new Request.Builder().url(url("/api/bridge/async/callable")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            String body = resp.body().string();
            assertTrue(resp.isSuccessful(), "status=" + resp.code() + " body=" + body);
            assertEquals("async", resp.header("X-Async-Filter"), "ASYNC 派发必须执行只映射 ASYNC 的 filter");
            // handled 复位：ASYNC filter 链跑完后响应体仍要写出（异步重放曾被 resetHandled 缺失吞成空 body）
            assertEquals("async-callable-result", body.trim(), "ASYNC 派发后的响应体不得为空");
        }
    }

    @Test
    void servletAsyncDispatch_runsOnlyAsyncMappedFilterAndWritesBody() throws IOException {
        Request request = new Request.Builder().url(url("/api/servlet-bridge/do-async-dispatch")).build();
        try (Response resp = CLIENT.newCall(request).execute()) {
            String body = resp.body().string();
            assertTrue(resp.isSuccessful(), "status=" + resp.code() + " body=" + body);
            assertEquals("async-dispatched", body.trim(), "目标 handler 必须重新写出 body");
            assertEquals("async-dispatch", resp.header("X-Async-Dispatch-Filter"),
                    "AsyncContext.dispatch(path) 必须执行声明 ASYNC 的 filter");
            assertNull(resp.header("X-Request-At-Async-Target"), "只声明 REQUEST 的 filter 不得参与 Servlet ASYNC 派发");
        }
    }

    @Test
    void dynamicServlet_doesNotCatchOtherPaths() throws IOException {
        Request request = new Request.Builder().url(url("/api/dyn/other")).build();
        try (Response response = CLIENT.newCall(request).execute()) {
            assertEquals(404, response.code(), "未映射路径必须 404，不能因为动态注册而兜底");
        }
    }
}
