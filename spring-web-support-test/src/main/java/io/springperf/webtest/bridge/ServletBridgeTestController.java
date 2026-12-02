package io.springperf.webtest.bridge;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.*;

@RestController
@RequestMapping("/servlet-bridge")
public class ServletBridgeTestController {

    /**
     * include 目标读取的 request attribute 名：{@code DynamicRegistrationInitializer} 注册的 INCLUDE filter 写入它。
     * <p>
     * include 的响应包装屏蔽了 header / status / flush，无法像 FORWARD 那样用响应头观察 filter 是否执行， 因此用 request attribute 把「跑过了」透传给目标
     * handler。
     * </p>
     */
    public static final String DYN_INCLUDE_MARKER = "X-Include-Filter";

    @GetMapping("/request-url")
    public Map<String, String> getRequestUrl(HttpServletRequest request) {
        Map<String, String> result = new HashMap<>();
        result.put("requestURL", request.getRequestURL().toString());
        result.put("requestURI", request.getRequestURI());
        result.put("queryString", request.getQueryString());
        result.put("scheme", request.getScheme());
        result.put("serverName", request.getServerName());
        result.put("serverPort", String.valueOf(request.getServerPort()));
        result.put("remoteAddr", request.getRemoteAddr());
        result.put("remoteHost", request.getRemoteHost());
        result.put("remotePort", String.valueOf(request.getRemotePort()));
        result.put("localAddr", request.getLocalAddr());
        result.put("localPort", String.valueOf(request.getLocalPort()));
        result.put("secure", String.valueOf(request.isSecure()));
        result.put("contextPath", request.getContextPath());
        result.put("servletPath", request.getServletPath());
        result.put("method", request.getMethod());
        return result;
    }

    @GetMapping("/redirect")
    public void redirect(HttpServletResponse response) throws IOException {
        response.sendRedirect("/api/servlet-bridge/redirect-target");
    }

    @GetMapping("/redirect-target")
    public String redirectTarget() {
        return "redirected";
    }

    /**
     * 桥接模式 SSE：返回 native {@code SseEmitter}，经 servlet 响应包装写出。 用于补齐桥接模式流式路径的 E2E（见 {@code ServletBridgeSseE2eTest}）。
     */
    @GetMapping(value = "/sse-stream", produces = "text/event-stream;charset=UTF-8")
    public io.springperf.web.core.async.stream.SseEmitter sseStream() {
        io.springperf.web.core.async.stream.SseEmitter emitter = new io.springperf.web.core.async.stream.SseEmitter();
        Thread worker = new Thread(() -> {
            try {
                emitter.send("bridge-a");
                Thread.sleep(30);
                emitter.send("bridge-b");
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, "bridge-sse-worker");
        worker.setDaemon(true);
        worker.start();
        return emitter;
    }

    /**
     * Spring 兼容的 mvc {@code SseEmitter}（extends ResponseBodyEmitter extends StreamEmitter）： 经
     * {@code ResponseBodyEmitterReturnValueResolver} 注入 encodeFunction 后走同一 native 内核。
     */
    @GetMapping(value = "/sse-mvc", produces = "text/event-stream;charset=UTF-8")
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter sseMvc() {
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter = new org.springframework.web.servlet.mvc.method.annotation.SseEmitter();
        Thread worker = new Thread(() -> {
            try {
                emitter.send("mvc-a");
                Thread.sleep(30);
                emitter.send("mvc-b");
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, "bridge-mvc-sse-worker");
        worker.setDaemon(true);
        worker.start();
        return emitter;
    }

    /** Spring 兼容的 {@code ResponseBodyEmitter}：非 SSE，按 codec 编码后顺序写出。 */
    @GetMapping(value = "/emitter", produces = "text/plain;charset=UTF-8")
    public org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter emitter() {
        org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter emitter = new org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter();
        Thread worker = new Thread(() -> {
            try {
                emitter.send("emitter-1");
                Thread.sleep(30);
                emitter.send("emitter-2");
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, "bridge-emitter-worker");
        worker.setDaemon(true);
        worker.start();
        return emitter;
    }

    /**
     * {@code StreamingResponseBody}：经 Callable 通道执行 {@code writeTo}，字节走既有 StreamSender 通道，
     * 由 {@code StreamingResponseBodyReturnValueResolver} 认领（见 ServletBridgeSseE2eTest）。
     */
    @GetMapping(value = "/streaming-response-body", produces = "text/plain;charset=UTF-8")
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody streamingResponseBody() {
        return out -> {
            out.write("srb-1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.write("srb-2".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        };
    }

    /**
     * 大流量：N 帧 × 1000 字节，每帧前 4 字节为大端帧号、其余填充 {@code 'x'}。
     * <p>
     * 帧号让客户端能逐帧校验「顺序 + 偏移 + 无丢帧」——单纯全填充同一字节时，帧顺序错乱或复用缓冲
     * 覆盖内容都无法被察觉。
     * </p>
     */
    @GetMapping(value = "/streaming-response-body-large", produces = "application/octet-stream")
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody streamingResponseBodyLarge(
            @RequestParam(value = "frames", defaultValue = "200") int frames) {
        return out -> {
            for (int i = 0; i < frames; i++) {
                byte[] chunk = new byte[1000];
                java.util.Arrays.fill(chunk, (byte) 'x');
                chunk[0] = (byte) (i >>> 24);
                chunk[1] = (byte) (i >>> 16);
                chunk[2] = (byte) (i >>> 8);
                chunk[3] = (byte) i;
                out.write(chunk);
            }
        };
    }

    /**
     * 写出任何字节之前抛异常。响应头已由 {@code flushChunked()} 提交，只能关连接
     * （客户端见 200 + 截断）——这是复用 {@code StreamSender} 的既定语义，与 SSE / Flux 一致。
     */
    @GetMapping(value = "/streaming-response-body-throw-before", produces = "text/plain;charset=UTF-8")
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody streamingResponseBodyThrowBefore() {
        return out -> {
            throw new IllegalStateException("srb-before-boom");
        };
    }

    /** 写出 5 帧后抛异常：已送达的字节保留，随后连接被截断（不得补一个 200 正常结束的尾巴）。 */
    @GetMapping(value = "/streaming-response-body-throw-mid", produces = "application/octet-stream")
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody streamingResponseBodyThrowMid() {
        return out -> {
            byte[] chunk = new byte[20000];
            java.util.Arrays.fill(chunk, (byte) 'y');
            out.write(chunk);
            try {
                // 留出时间让 StreamSender 把已入队的帧真正写出，客户端才能断言「前缀已送达」
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("srb-mid-boom");
        };
    }

    /** 0 字节：仍须写出终止块，客户端能读到 EOF 而不是挂到读超时。 */
    @GetMapping(value = "/streaming-response-body-empty", produces = "text/plain;charset=UTF-8")
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody streamingResponseBodyEmpty() {
        return out -> {
        };
    }

    /**
     * 慢速长流（每 5ms 一帧 8KB，最长约 10s）：供「客户端提前断开」用例使用。
     * <p>
     * 客户端关闭后，下一次 {@code sendFrame} 必须尽快失败并让异步引用归零——不能把整个流「写」完
     * （全部丢弃、CPU 空转），也不能卡在背压自旋里。
     * </p>
     */
    @GetMapping(value = "/streaming-response-body-slow", produces = "application/octet-stream")
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody streamingResponseBodySlow() {
        return out -> {
            byte[] chunk = new byte[8192];
            java.util.Arrays.fill(chunk, (byte) 'z');
            for (int i = 0; i < 2000; i++) {
                out.write(chunk);
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        };
    }

    /** {@code ResponseEntity} 形态：status/headers 必须生效。 */
    @GetMapping("/streaming-response-body-entity")
    public org.springframework.http.ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> streamingResponseBodyEntity() {
        return org.springframework.http.ResponseEntity.status(201)
                .header("X-Srb", "yes")
                .contentType(org.springframework.http.MediaType.TEXT_PLAIN)
                .body(out -> out.write("entity-srb".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** 无 {@code produces}：不得编造 Content-Type。 */
    @GetMapping("/streaming-response-body-no-produces")
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody streamingResponseBodyNoProduces() {
        return out -> out.write("no-produces".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** 桥接模式 SSE 异常终止：发一段后 completeWithError → 截断收尾（与 native 语义一致）。 */
    @GetMapping(value = "/sse-error", produces = "text/event-stream;charset=UTF-8")
    public io.springperf.web.core.async.stream.SseEmitter sseError() {
        io.springperf.web.core.async.stream.SseEmitter emitter = new io.springperf.web.core.async.stream.SseEmitter();
        Thread worker = new Thread(() -> {
            try {
                emitter.send("bridge-err-1");
                Thread.sleep(50);
                emitter.completeWithError(new IllegalStateException("bridge-boom"));
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, "bridge-sse-error-worker");
        worker.setDaemon(true);
        worker.start();
        return emitter;
    }

    @GetMapping("/mime-type")
    public Map<String, String> getMimeType(@RequestParam String file, HttpServletRequest request) {
        Map<String, String> result = new HashMap<>();
        result.put("mimeType", request.getServletContext().getMimeType(file));
        return result;
    }

    /** 处理器抛异常 → 期望 500（用于桥接 vs native 错误码一致性对照）。 */
    @GetMapping("/error-500")
    public String error500() {
        throw new IllegalStateException("bridge-boom");
    }

    /** 异步超时（150ms）→ 期望与 native 相同的超时状态码对照。 */
    @GetMapping("/async-timeout")
    public org.springframework.web.context.request.async.DeferredResult<String> asyncTimeout() {
        org.springframework.web.context.request.async.DeferredResult<String> result = new org.springframework.web.context.request.async.DeferredResult<>(
                150L);
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(800);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            result.setResult("bridge-late");
        }, "bridge-async-timeout-worker");
        worker.setDaemon(true);
        worker.start();
        return result;
    }

    @GetMapping("/server-info")
    public Map<String, String> getServerInfo(HttpServletRequest request) {
        Map<String, String> result = new HashMap<>();
        result.put("serverInfo", request.getServletContext().getServerInfo());
        result.put("majorVersion", String.valueOf(request.getServletContext().getMajorVersion()));
        result.put("contextPath", request.getServletContext().getContextPath());
        result.put("servletContextName", request.getServletContext().getServletContextName());
        return result;
    }

    @GetMapping("/character-encoding")
    public Map<String, String> getCharacterEncoding(HttpServletRequest request) {
        Map<String, String> result = new HashMap<>();
        result.put("characterEncoding", request.getCharacterEncoding());
        result.put("contentType", request.getContentType());
        result.put("protocol", request.getProtocol());
        result.put("dispatcherType", request.getDispatcherType().name());
        return result;
    }

    /**
     * 只验证 Servlet 响应 API 本身：显式 setContentType 后由 Servlet 侧自行写出 getContentType() 回读值，
     * 返回 void，避免「显式 Content-Type + @ResponseBody 返回值」两种语义叠加导致返回值被丢弃。
     */
    @PostMapping("/content-type")
    public void setContentType(@RequestBody Map<String, String> body, HttpServletResponse response) throws IOException {
        response.setContentType(body.get("contentType"));
        response.getWriter().write(response.getContentType() + "|" + response.getCharacterEncoding());
    }

    /** 显式 Content-Type 与返回值类型无匹配 converter：用于锁定「不得静默 200 空 body」的契约。 */
    @GetMapping("/content-type-conflict")
    public Map<String, String> contentTypeConflict(HttpServletResponse response) {
        response.setContentType("text/plain");
        return Collections.singletonMap("shouldNot", "be-silently-dropped");
    }

    @GetMapping("/auth-type")
    public Map<String, String> getAuthType(HttpServletRequest request) {
        Map<String, String> result = new HashMap<>();
        result.put("authType", request.getAuthType());
        result.put("remoteUser", request.getRemoteUser());
        result.put("userPrincipal", String.valueOf(request.getUserPrincipal()));
        return result;
    }

    @PostMapping("/login")
    public Map<String, String> login(@RequestParam String username, @RequestParam String password,
            HttpServletRequest request) throws javax.servlet.ServletException {
        request.login(username, password);
        Map<String, String> result = new HashMap<>();
        javax.servlet.http.HttpSession session = request.getSession(false);
        result.put("sessionId", session != null ? session.getId() : null);
        result.put("remoteUser", request.getRemoteUser());
        return result;
    }

    @PostMapping("/logout")
    public Map<String, String> logout(HttpServletRequest request) throws javax.servlet.ServletException {
        request.logout();
        Map<String, String> result = new HashMap<>();
        javax.servlet.http.HttpSession session = request.getSession(false);
        result.put("sessionId", session != null ? session.getId() : null);
        result.put("remoteUser", request.getRemoteUser());
        return result;
    }

    @GetMapping("/session")
    public Map<String, String> getSession(HttpServletRequest request) {
        javax.servlet.http.HttpSession session = request.getSession(true);
        Map<String, String> result = new HashMap<>();
        result.put("sessionId", session.getId());
        result.put("creationTime", String.valueOf(session.getCreationTime()));
        result.put("maxInactiveInterval", String.valueOf(session.getMaxInactiveInterval()));
        result.put("new", String.valueOf(session.isNew()));
        return result;
    }

    @GetMapping("/do-forward")
    public void doForward(HttpServletRequest request, HttpServletResponse response) throws Exception {
        request.getRequestDispatcher("/servlet-bridge/forward-target").forward(request, response);
    }

    @GetMapping("/forward-target")
    public String forwardTarget() {
        return "forwarded";
    }

    @GetMapping("/do-include")
    public void doInclude(HttpServletRequest request, HttpServletResponse response) throws Exception {
        request.getRequestDispatcher("/servlet-bridge/include-target").include(request, response);
        response.getWriter().write("+after-include");
    }

    @GetMapping("/include-target")
    public String includeTarget(HttpServletRequest request) {
        // include 目标响应被屏蔽了 header/status，只能靠 request attribute 观察 INCLUDE 派发的 filter 是否执行过
        Object marker = request.getAttribute(DYN_INCLUDE_MARKER);
        return marker == null ? "included" : "included[" + marker + "]";
    }

    /** Servlet 原生异步派发：验证 AsyncContext.dispatch(path) 只走 ASYNC 映射，且目标 handler 仍写出 body。 */
    @GetMapping("/do-async-dispatch")
    public void doAsyncDispatch(HttpServletRequest request) {
        javax.servlet.AsyncContext asyncContext = request.startAsync();
        asyncContext.dispatch("/servlet-bridge/async-dispatch-target");
    }

    @GetMapping("/async-dispatch-target")
    public String asyncDispatchTarget() {
        return "async-dispatched";
    }

    /**
     * 原生 Servlet 异步：写入 body 后只调用 complete()（不 flush），用于验证响应是否正确提交。
     */
    @GetMapping("/async-complete-no-flush")
    public void asyncCompleteNoFlush(HttpServletRequest request, HttpServletResponse response) throws IOException {
        jakarta.servlet.AsyncContext asyncContext = request.startAsync();
        response.getWriter().write("async-complete-body");
        asyncContext.complete();
    }

    @PostMapping("/parts")
    public Map<String, Object> getParts(HttpServletRequest request) throws Exception {
        Map<String, Object> result = new HashMap<>();
        java.util.Collection<javax.servlet.http.Part> parts = request.getParts();
        result.put("count", parts.size());
        java.util.List<String> partNames = new java.util.ArrayList<>();
        for (javax.servlet.http.Part part : parts) {
            partNames.add(part.getName());
        }
        result.put("names", partNames);
        return result;
    }
}
