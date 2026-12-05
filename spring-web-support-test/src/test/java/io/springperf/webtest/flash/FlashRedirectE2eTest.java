package io.springperf.webtest.flash;

import io.springperf.webtest.BaseE2ETest;
import okhttp3.FormBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PRG + flash 的真实 HTTP 链路（真实 Netty 管线 + Servlet 会话）：POST 重定向 → 携会话 cookie GET 目标页。
 * <p>
 * 守护点：Location 的 fragment 不参与目标匹配。修复前 {@code /e2e-flash/target#sec?x=1} 会把 {@code x=1} 记成目标请求参数， 而后续 GET 不带
 * {@code x}，flash 因此命中不了、滞留到 3 分钟过期——单测里「存了什么」看得见，「能不能被下一次请求认领」看不见， 所以这段必须走端到端。
 * </p>
 */
class FlashRedirectE2eTest extends BaseE2ETest {

    /** 共享 E2E 应用配置了 server.servlet.context-path=/api，请求必须带此前缀。 */
    private static final String BASE = "/api";

    /** 需要读 Location / Set-Cookie，不能跟随重定向。 */
    private static final OkHttpClient NO_FOLLOW = CLIENT.newBuilder().followRedirects(false).build();

    @Test
    void postRedirect_fragmentQuery_flashVisibleOnTargetOnlyOnce() throws Exception {
        String cookie;
        String location;
        Request post = new Request.Builder().url(url(BASE + "/e2e-flash/source")).post(new FormBody.Builder().build())
                .build();
        try (Response resp = NO_FOLLOW.newCall(post).execute()) {
            String body = resp.body() != null ? resp.body().string() : "";
            assertEquals(302, resp.code(), "redirect: 视图应回 302，实际 " + resp.code() + " body=" + body);
            location = resp.header("Location");
            assertNotNull(location, "302 响应必须带 Location");
            assertTrue(location.endsWith("#sec?x=1"), "Location 应保留 fragment 原样，实际 " + location);
            cookie = sessionCookie(resp);
        }
        assertNotNull(cookie, "保存 flash 需要会话，响应应种下 JSESSIONID");

        assertEquals("hello-flash", get(BASE + "/e2e-flash/target", cookie), "fragment 里的 '?' 不参与匹配，flash 必须在目标页可见");
        assertEquals("", get(BASE + "/e2e-flash/target", cookie), "flash 一次性消费，第二次请求不得再出现");
    }

    private String get(String path, String cookie) throws IOException {
        Request req = new Request.Builder().url(url(path)).header("Cookie", cookie).get().build();
        try (Response resp = NO_FOLLOW.newCall(req).execute()) {
            assertEquals(200, resp.code(), "目标页应正常渲染，实际状态 " + resp.code());
            return resp.body() != null ? resp.body().string() : "";
        }
    }

    private static String sessionCookie(Response resp) {
        for (String header : resp.headers("Set-Cookie")) {
            if (header.startsWith("JSESSIONID=")) {
                return header.split(";")[0];
            }
        }
        return null;
    }
}
