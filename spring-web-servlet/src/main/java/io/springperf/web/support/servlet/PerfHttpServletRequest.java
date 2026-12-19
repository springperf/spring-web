package io.springperf.web.support.servlet;

import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.cookie.ServerCookieDecoder;
import io.springperf.web.core.async.AsyncSupportUtils;
import io.springperf.web.core.async.PerfAsyncWebRequest;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.http.support.HttpInputMessagePart;
import io.springperf.web.support.servlet.session.PerfHttpSession;
import io.springperf.web.support.servlet.session.PerfHttpSessionManager;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ReadListener;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.SessionTrackingMode;
import jakarta.servlet.http.HttpUpgradeHandler;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.lang.Nullable;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.*;

public class PerfHttpServletRequest extends AbstractFastFailHttpServletRequest {

    private WebServerHttpRequest request;
    private boolean sessionFlushListenerRegistered;
    private volatile Cookie[] cookies;
    private DispatcherType dispatcherType = DispatcherType.REQUEST;
    private volatile boolean calledInputStream;
    private volatile boolean calledReader;

    /**
     * getRequestedSessionId 的「客户端提交的 id」部分缓存（cookie 或 URL 路径参数）。
     * <p>
     * 该值在一次请求内不变（cookie 头与 URI 固定），但其解析涉及遍历 Cookie[]、逐字符扫 URI、 {@link #indexOfIgnoreCase} 的 O(n×token) 匹配；而 getSession
     * / isRequestedSessionIdValid / isRequestedSessionIdFromXxx / 响应侧 encodeSessionUrl 会在一次请求内反复调用，故解析一次后缓存。
     * </p>
     * <p>
     * <b>只缓存客户端提交部分，不缓存「回退到本次新建会话 id」的结果</b>：后者在请求处理过程中随 getSession(true) 的出现而变化，必须每次动态读取 {@link #getCachedSession()}。
     * </p>
     */
    private volatile String cachedClientSessionId;
    /** cachedClientSessionId 是否已解析（双检锁的发布标志）。 */
    private volatile boolean clientSessionIdParsed;

    public PerfHttpServletRequest(WebServerHttpRequest request) {
        this.request = request;
        applyContainerRequestEncoding();
    }

    /**
     * {@code server.servlet.encoding.charset}：容器级请求编码在适配器创建期写入 （早于任何业务代码与参数解析，构成"默认值"；业务后续显式 setCharacterEncoding 仍可覆盖，
     * force-request=true 时该覆盖被忽略——见 {@link #setCharacterEncoding}）。
     * <p>
     * rebind（Filter 包装）时对新 delegate 重新应用：Filter 包装发生在参数解析之前， 否则容器编码丢失、参数退回委托默认 UTF-8 解码。
     * </p>
     */
    private void applyContainerRequestEncoding() {
        try {
            io.springperf.web.support.servlet.context.PerfServletContext sc = request.getWebContext()
                    .getWebComponent(io.springperf.web.support.servlet.context.PerfServletContext.class);
            if (sc != null) {
                request.setCharacterEncoding(java.nio.charset.Charset.forName(sc.getRequestCharacterEncoding()));
            }
        } catch (Exception ignored) {
            // 无 WebContext/Servlet 组件（如单测桩环境）或非法 charset：保持委托默认 UTF-8
        }
    }

    /**
     * 重新绑定底层的 {@link WebServerHttpRequest} 委托对象。 当 WebFilter 包装了请求后调用，使此 {@code PerfHttpServletRequest}
     * 后续操作指向包装后的请求，而非创建新实例。
     */
    /**
     * 供子类（如 {@link NettyHttpServletRequest}）访问底层委托对象。
     */
    protected WebServerHttpRequest getDelegateRequest() {
        return request;
    }

    /** 供同应用的桥接层（如 RequestContextUtils shim）取回框架原生请求。 */
    public WebServerHttpRequest getWebRequest() {
        return request;
    }

    /**
     * 供子类访问底层响应委托对象。
     */
    protected WebServerHttpResponse getDelegateResponse() {
        HttpServletResponse resp = ServletAttribute.getResponse(request.getRequestContext());
        if (resp instanceof PerfHttpServletResponse) {
            return ((PerfHttpServletResponse) resp).getResponse();
        }
        return null;
    }

    public void rebind(WebServerHttpRequest request) {
        if (this.request != request) {
            this.request = request;
            this.cookies = null;
            // 底层委托变了（Filter 包装）：cookie 头/URI 可能不同，客户端 session id 解析结果必须失效
            this.cachedClientSessionId = null;
            this.clientSessionIdParsed = false;
            this.requestedSessionIdFromCookie = false;
            this.requestedSessionIdFromUrl = false;
            applyContainerRequestEncoding();
        }
    }

    @Override
    public String getMethod() {
        return request.getMethodValue();
    }

    @Override
    public String getRequestURI() {
        return request.getUriStr();
    }

    @Override
    public String getServletPath() {
        return request.getPath();
    }

    @Override
    public StringBuffer getRequestURL() {
        StringBuffer sb = new StringBuffer(64);
        // scheme 只取一次：getScheme() 可能走 header/配置解析，原实现调了两次
        String scheme = getScheme();
        sb.append(scheme).append("://");
        sb.append(getServerName());
        int port = getServerPort();
        if ((!"http".equals(scheme) || port != 80) && (!"https".equals(scheme) || port != 443)) {
            sb.append(':').append(port);
        }
        sb.append(getRequestURI());
        return sb;
    }

    @Override
    public String getQueryString() {
        String uri = request.getUriStrWithQuery();
        int idx = uri.indexOf('?');
        return idx >= 0 ? uri.substring(idx + 1) : null;
    }

    @Override
    public String getPathInfo() {
        return "";
    }

    @Override
    public String getContextPath() {
        return request.getWebContext().getContextPath();
    }

    @Override
    public String getHeader(String name) {
        return request.getHeaders().getFirst(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        // MultiValueMap.get 声明为 @Nullable：Servlet 契约要求无该头时返回空枚举，而非 NPE
        java.util.List<String> values = request.getHeaders().get(name);
        return Collections.enumeration(values != null ? values : Collections.emptyList());
    }

    @Override
    public Enumeration<String> getHeaderNames() {
        // Spring 7 移除了 HttpHeaders.keySet，改用 headerSet()（两版本签名一致）
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, List<String>> e : request.getHeaders().headerSet()) {
            names.add(e.getKey());
        }
        return Collections.enumeration(names);
    }

    @Override
    public long getDateHeader(String name) {
        String value = getHeader(name);
        // Servlet 规范：头不存在返回 -1；存在但无法解析为 RFC 日期时抛 IllegalArgumentException
        return value != null ? HttpHeaderDateParser.parseDate(value) : -1;
    }

    @Override
    public int getIntHeader(String name) {
        String v = getHeader(name);
        return v != null ? Integer.parseInt(v) : -1;
    }

    @Override
    public String getContentType() {
        return request.getHeaders().getFirst(HttpHeaders.Names.CONTENT_TYPE);
    }

    @Override
    public int getContentLength() {
        return request.getContentLength();
    }

    @Override
    public long getContentLengthLong() {
        return request.getContentLength();
    }

    @Override
    public ServletInputStream getInputStream() {
        if (calledReader) {
            throw new IllegalStateException("getReader() has already been called");
        }
        calledInputStream = true;
        return createInputStream();
    }

    private NettyServletInputStream createInputStream() {
        try {
            return new NettyServletInputStream(request.getBody());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public BufferedReader getReader() throws IOException {
        if (calledInputStream) {
            throw new IllegalStateException("getInputStream() has already been called");
        }
        calledReader = true;
        // 请求无 charset 时回退框架默认 UTF-8（与 BaseWebServerHttpRequest 一致）。
        // 修复前 getCharacterEncoding() 返回 null → InputStreamReader(stream, null) → IllegalArgumentException。
        String encoding = getCharacterEncoding();
        return new BufferedReader(new InputStreamReader(createInputStream(),
                encoding != null ? encoding : StandardCharsets.UTF_8.name()));
    }

    @Override
    public String getCharacterEncoding() {
        return request.getCharacterEncoding() == null ? null : request.getCharacterEncoding().name();
    }

    @Override
    public void setCharacterEncoding(String env) {
        // server.servlet.encoding.force-request=true：忽略业务显式设置，保持 ServletContext 配置 charset。
        // getServletContext() 在无容器上下文时可能抛 UnsupportedOperationException，此时按未强制处理。
        try {
            ServletContext sc = getServletContext();
            if (sc instanceof io.springperf.web.support.servlet.context.PerfServletContext
                    && ((io.springperf.web.support.servlet.context.PerfServletContext) sc).isForceRequestEncoding()) {
                return;
            }
        } catch (Exception ignored) {
            // 无 ServletContext：不强制
        }
        request.setCharacterEncoding(Charset.forName(env));
    }

    @Override
    public Locale getLocale() {
        return request.getLocales().get(0);
    }

    @Override
    public Enumeration<Locale> getLocales() {
        return Collections.enumeration(request.getLocales());
    }

    @Override
    public String getParameter(String name) {
        return request.getParameter(name);
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        return request.getParameterMapArray();
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return Collections.enumeration(request.getParameterMap().keySet());
    }

    @Override
    public String[] getParameterValues(String name) {
        return request.getParameterValues(name);
    }

    @Override
    public Object getAttribute(String name) {
        return request.getRequestContext().getAttribute(name);
    }

    @Override
    public Enumeration<String> getAttributeNames() {
        return Collections.enumeration(request.getRequestContext().getAttributes().keySet());
    }

    @Override
    public void setAttribute(String name, Object o) {
        request.getRequestContext().setAttribute(name, o);
    }

    @Override
    public void removeAttribute(String name) {
        request.getRequestContext().removeAttribute(name);
    }

    @Override
    public int getServerPort() {
        return request.getWebContext().getProps().getInt(io.springperf.web.context.PropertiesConstant.SERVER_PORT);
    }

    @Override
    public String getScheme() {
        return "http";
    }

    @Override
    public String getServerName() {
        String host = getHeader("Host");
        if (host == null) {
            return "localhost";
        }
        int colonIdx = host.lastIndexOf(':');
        int bracketIdx = host.lastIndexOf(']');
        if (colonIdx > bracketIdx) {
            return host.substring(0, colonIdx);
        }
        return host;
    }

    @Override
    public String getLocalAddr() {
        return "127.0.0.1";
    }

    @Override
    public String getRemoteAddr() {
        return "127.0.0.1";
    }

    @Override
    public String getRemoteHost() {
        return getRemoteAddr();
    }

    @Override
    public DispatcherType getDispatcherType() {
        return dispatcherType;
    }

    public void setDispatcherType(DispatcherType dispatcherType) {
        this.dispatcherType = dispatcherType;
    }

    @Override
    public RequestDispatcher getRequestDispatcher(String path) {
        if (path == null) {
            return null;
        }
        return new PerfRequestDispatcher(path);
    }

    @Override
    public ServletContext getServletContext() {
        io.springperf.web.support.servlet.context.PerfServletContext ctx = request.getWebContext()
                .getWebComponent(io.springperf.web.support.servlet.context.PerfServletContext.class);
        if (ctx != null) {
            return ctx;
        }
        return super.getServletContext();
    }

    // ===================== Multipart (fallback) =====================

    @Override
    public Collection<jakarta.servlet.http.Part> getParts() throws IOException, ServletException {
        org.springframework.util.MultiValueMap<String, HttpInputMessagePart> partMap = request.getPartMap();
        if (partMap == null) {
            throw new ServletException("Not a multipart request");
        }
        List<jakarta.servlet.http.Part> result = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, List<HttpInputMessagePart>> entry : partMap.entrySet()) {
            for (HttpInputMessagePart part : entry.getValue()) {
                result.add(new ServletPartAdapter(part));
            }
        }
        return result;
    }

    @Override
    public jakarta.servlet.http.Part getPart(String name) throws IOException, ServletException {
        org.springframework.util.MultiValueMap<String, HttpInputMessagePart> partMap = request.getPartMap();
        if (partMap == null) {
            throw new ServletException("Not a multipart request");
        }
        List<HttpInputMessagePart> parts = partMap.get(name);
        if (parts == null || parts.isEmpty()) {
            return null;
        }
        return new ServletPartAdapter(parts.get(0));
    }

    // ===================== Async =====================

    @Override
    public AsyncContext startAsync() throws IllegalStateException {
        PerfAsyncContext existing = PerfAsyncContext.get(request.getRequestContext());
        if (existing != null) {
            // Servlet 规范：同一异步周期内再次 startAsync 必须失败（否则二次启动被静默吞成同一个上下文）
            throw new IllegalStateException("startAsync() has already been called for this request");
        }
        WebServerHttpResponse webResponse = getDelegateResponse();
        if (webResponse == null) {
            throw new IllegalStateException("Cannot start async: no WebServerHttpResponse available");
        }
        PerfAsyncWebRequest asyncWebRequest = (PerfAsyncWebRequest) AsyncSupportUtils.getAsyncWebRequest(request,
                webResponse);
        asyncWebRequest.startAsync();
        PerfAsyncContext asyncContext = new PerfAsyncContext(asyncWebRequest, request, webResponse, this,
                ServletAttribute.getResponse(request.getRequestContext()), true);
        PerfAsyncContext.set(request.getRequestContext(), asyncContext);
        return asyncContext;
    }

    @Override
    public AsyncContext startAsync(ServletRequest servletRequest, ServletResponse servletResponse)
            throws IllegalStateException {
        PerfAsyncContext existing = PerfAsyncContext.get(request.getRequestContext());
        if (existing != null) {
            throw new IllegalStateException("startAsync() has already been called for this request");
        }
        WebServerHttpResponse webResponse = getDelegateResponse();
        if (webResponse == null) {
            throw new IllegalStateException("Cannot start async: no WebServerHttpResponse available");
        }
        PerfAsyncWebRequest asyncWebRequest = (PerfAsyncWebRequest) AsyncSupportUtils.getAsyncWebRequest(request,
                webResponse);
        asyncWebRequest.startAsync();
        HttpServletResponse ownResponse = ServletAttribute.getResponse(request.getRequestContext());
        // 规范 hasOriginalRequestAndResponse()：仅当传入的正是本包装的原始 request/response 时才为 true
        boolean originalRequestResponse = servletRequest == this && servletResponse == ownResponse;
        PerfAsyncContext asyncContext = new PerfAsyncContext(asyncWebRequest, request, webResponse, servletRequest,
                servletResponse, originalRequestResponse);
        PerfAsyncContext.set(request.getRequestContext(), asyncContext);
        return asyncContext;
    }

    @Override
    public boolean isAsyncStarted() {
        PerfAsyncContext ctx = PerfAsyncContext.get(request.getRequestContext());
        // 规范：已 complete / 已 dispatch 的请求不再处于异步模式（属性本身不清理，故需查状态）
        return ctx != null && !ctx.isCompleted();
    }

    @Override
    public boolean isAsyncSupported() {
        return true;
    }

    @Override
    public AsyncContext getAsyncContext() {
        PerfAsyncContext ctx = PerfAsyncContext.get(request.getRequestContext());
        if (ctx == null) {
            throw new IllegalStateException("Async not started");
        }
        return ctx;
    }

    // ===================== Upgrade =====================

    @Override
    public <T extends HttpUpgradeHandler> T upgrade(Class<T> handlerClass) throws IOException, ServletException {
        try {
            T handler = handlerClass.getDeclaredConstructor().newInstance();
            WebServerHttpResponse webResponse = getDelegateResponse();
            if (webResponse != null) {
                webResponse.setStatusCode(org.springframework.http.HttpStatus.SWITCHING_PROTOCOLS);
                webResponse.getHeaders().set(io.netty.handler.codec.http.HttpHeaderNames.CONNECTION.toString(),
                        io.netty.handler.codec.http.HttpHeaderValues.UPGRADE.toString());
                webResponse.getHeaders().set(io.netty.handler.codec.http.HttpHeaderNames.UPGRADE.toString(),
                        "websocket");
                webResponse.setHandled();
            }
            HttpServletResponse servletResp = ServletAttribute.getResponse(request.getRequestContext());
            PerfWebConnection connection = new PerfWebConnection(getInputStream(),
                    servletResp != null ? servletResp.getOutputStream() : null);
            Thread handlerThread = new Thread(() -> {
                try {
                    handler.init(connection);
                } catch (Exception e) {
                    throw new RuntimeException("HttpUpgradeHandler.init failed", e);
                }
            }, "upgrade-handler-" + handlerClass.getSimpleName());
            handlerThread.setDaemon(true);
            handlerThread.start();
            return handler;
        } catch (Exception e) {
            throw new ServletException("Failed to create HttpUpgradeHandler: " + handlerClass, e);
        }
    }

    // ===================== Cookies =====================

    /** 无 Cookie 请求共享的空数组：零长度数组无法被调用方修改，按请求复用不改变 Servlet 语义。 */
    private static final Cookie[] EMPTY_COOKIES = new Cookie[0];

    @Override
    public Cookie[] getCookies() {
        Cookie[] result = cookies;
        if (result != null) {
            return result;
        }
        org.springframework.http.HttpHeaders h = request.getHeaders();
        // 保留判空：本仓有意容忍协作者（含测试替身）返回 null。静态分析能证明真实实现恒非空，
        // 但删掉会破坏该容错契约（同类容错在 JsrEndpointScanner 有专门测试），故按 RCN 的
        // 已知误报处理，不删守卫。
        if (h == null) {
            cookies = EMPTY_COOKIES;
            return cookies;
        }
        String cookieHeader = h.getFirst(HttpHeaders.Names.COOKIE);
        if (cookieHeader == null || cookieHeader.isEmpty()) {
            cookies = EMPTY_COOKIES;
            return cookies;
        }
        Set<io.netty.handler.codec.http.cookie.Cookie> decoded = ServerCookieDecoder.STRICT.decode(cookieHeader);
        result = new Cookie[decoded.size()];
        int i = 0;
        for (io.netty.handler.codec.http.cookie.Cookie c : decoded) {
            result[i++] = new Cookie(c.name(), c.value());
        }
        cookies = result;
        return result;
    }

    // ===================== Session =====================

    /** 会话 id 是否来自客户端 Cookie（getRequestedSessionId 解析时判定，供 isRequestedSessionIdFromCookie 使用）。 */
    private volatile boolean requestedSessionIdFromCookie;

    /** 会话 id 是否来自请求 URI 的 {@code ;jsessionid=}（URL 重写回读，供 isRequestedSessionIdFromURL 使用）。 */
    private volatile boolean requestedSessionIdFromUrl;

    @Override
    public String getRequestedSessionId() {
        // 修正 2-21：优先返回客户端提交的 session id（cookie），符合 Servlet 规范。
        // 此 id 用于会话固定检测、isRequestedSessionIdValid 等语义，必须反映「客户端实际携带」的标识，
        // 而非本次请求内新建/轮换后的 id（如 changeSessionId 之后）。
        String fromClient = resolveClientSessionId();
        // cookie 命中即视为「客户端已提交」，即使其 value 为空也不回退到本次新建的会话 id
        // （与改动前一致：命中后直接返回 cookie.getValue()）。仅当 cookie/URL 都未命中时才回退。
        if (requestedSessionIdFromCookie || fromClient != null) {
            return fromClient;
        }
        // 请求未携带任何 session 标识、但本次请求已新建会话时，回退到新建 id（供 URL 重写编码 jsessionid）。
        // 这一段是动态的（getSession(true) 可能在请求处理中途发生），不能进缓存，须每次读取。
        PerfHttpSession cached = getCachedSession();
        return cached != null ? cached.getId() : null;
    }

    /**
     * 解析并缓存「客户端提交的 session id」（cookie 优先，其次 URL 路径参数），同时维护两个来源标志。
     * <p>
     * 双检锁：cookie/URI 在一次请求内不变，且解析有实际成本（Cookie 头全量解码 + 遍历 Cookie[] + URI 逐字符扫描 + 大小写不敏感匹配），一次请求内被多处调用，故只解析一次。volatile 写
     * {@link #clientSessionIdParsed} 发布结果，读侧首次判断无锁。
     * <p>
     * Cookie 侧先做零分配快探测（{@link #mayContainSessionCookie}）：原始 Cookie 头里没有配置的 session cookie 名时， 跳过 {@link #getCookies()}
     * 的 Netty 全量解码。注意<b>不能跳过后面的 URI 回读</b>，否则 URL 重写跟踪模式会失效。
     * </p>
     *
     * @return 客户端提交的 id；null 表示客户端未携带（此时调用方需回退到新建会话 id）
     */
    private String resolveClientSessionId() {
        if (clientSessionIdParsed) {
            return cachedClientSessionId;
        }
        synchronized (this) {
            if (clientSessionIdParsed) {
                return cachedClientSessionId;
            }
            String cookieName = DEFAULT_SESSION_COOKIE_NAME;
            PerfHttpSessionManager manager = getSessionManager();
            if (manager != null) {
                cookieName = manager.getCookieName();
            }
            Cookie[] allCookies = mayContainSessionCookie(cookieName) ? getCookies() : null;
            if (allCookies != null) {
                for (Cookie cookie : allCookies) {
                    if (cookieName.equals(cookie.getName())) {
                        requestedSessionIdFromCookie = true;
                        requestedSessionIdFromUrl = false;
                        cachedClientSessionId = cookie.getValue();
                        clientSessionIdParsed = true;
                        return cachedClientSessionId;
                    }
                }
            }
            requestedSessionIdFromCookie = false;
            // URL 重写回读（Servlet 规范 §7.1）：/path;jsessionid=ID。Cookie 优先于 URL 路径参数
            // （与 Tomcat 一致）。这是 URL 跟踪模式的读侧——只写不读会让跨请求会话静默丢失。
            // 无分号时不可能存在 ;jsessionid=，直接跳过 getUriStr()，避免带 query 请求每请求 substring/byte[]
            // 分配及整段 URI 扫描；raw URI 不可用（测试替身等）时保留原路径。
            String fromUrl = null;
            String rawUri = request.getUriStrWithQuery();
            if (rawUri == null || rawUri.indexOf(';') >= 0) {
                fromUrl = parseSessionIdFromUri(request.getUriStr());
            }
            cachedClientSessionId = fromUrl;
            requestedSessionIdFromUrl = fromUrl != null;
            clientSessionIdParsed = true;
            return cachedClientSessionId;
        }
    }

    /**
     * session cookie 的零分配快探测：原始 Cookie 头里连配置的 cookie 名都没有时，{@link #getCookies()} 必然找不到它， 因此可以直接跳过 Netty
     * {@code ServerCookieDecoder.STRICT.decode()} 全量解码及其 {@code Set}/{@code Cookie[]}/{@code Cookie} 分配。
     * <p>
     * 保守匹配用裸 cookie 名（不带 {@code =}）：任何能被 STRICT 解码成该名字的片段都必然字面包含它； 误命中（名字恰好出现在别的 cookie 值里）只是退回原路径，不产生正确性风险。headers 为
     * null 或没有 Cookie 头时也走原路径， 既保持 {@link #getCookies()} 的容错契约，又让空结果照常缓存。
     * </p>
     */
    private boolean mayContainSessionCookie(String cookieName) {
        if (cookieName == null || cookieName.isEmpty()) {
            return true;
        }
        org.springframework.http.HttpHeaders headers = request.getHeaders();
        if (headers == null) {
            return true;
        }
        String cookieHeader = headers.getFirst(HttpHeaders.Names.COOKIE);
        return cookieHeader == null || cookieHeader.indexOf(cookieName) >= 0;
    }

    /**
     * 从原始请求 URI 中解析 {@code ;jsessionid=<id>}（Servlet 规范 §7.1 URL 重写）。
     * <p>
     * 参数名固定为小写 {@code jsessionid}（与 {@code encodeURL} 写出侧一致，Tomcat 同样使用固定名）， 大小写不敏感匹配；取值止于 {@code / ? ; #}。未携带时返回
     * {@code null}。
     * </p>
     * <p>
     * <b>只在路径段中匹配</b>：先切掉 query 与 fragment，再在剩余的 path 里找 {@code ;jsessionid=}。 路径参数是 Servlet 规范定义在 URI
     * <i>路径段</i>上的语法（{@code /a/seg;jsessionid=X/b}），query 是普通数据； 若允许从 query 里读会话标识，攻击者可用
     * {@code /any?u=;jsessionid=<known-id>} 把已知 id 注入受害者的会话解析 —— 标准会话固定向量。
     * </p>
     */
    static String parseSessionIdFromUri(String uri) {
        if (uri == null) {
            return null;
        }
        String path = stripQueryAndFragment(uri);
        final String token = ";jsessionid=";
        int idx = indexOfIgnoreCase(path, token);
        if (idx < 0) {
            return null;
        }
        int valueStart = idx + token.length();
        int end = valueStart;
        int len = path.length();
        while (end < len) {
            char c = path.charAt(end);
            if (c == '/' || c == '?' || c == ';' || c == '#') {
                break;
            }
            end++;
        }
        return end == valueStart ? null : path.substring(valueStart, end);
    }

    /** 切掉 URI 的 query / fragment 部分，只保留 path（首个 {@code ?} 或 {@code #} 之前的内容）。 */
    private static String stripQueryAndFragment(String uri) {
        for (int i = 0; i < uri.length(); i++) {
            char c = uri.charAt(i);
            if (c == '?' || c == '#') {
                return uri.substring(0, i);
            }
        }
        return uri;
    }

    private static int indexOfIgnoreCase(String s, String token) {
        int limit = s.length() - token.length();
        for (int i = 0; i <= limit; i++) {
            if (s.regionMatches(true, i, token, 0, token.length())) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public HttpSession getSession(boolean create) {
        // Check cached session in request attributes
        PerfHttpSession cached = getCachedSession();
        if (cached != null && !cached.isInvalid()) {
            return cached;
        }

        PerfHttpSessionManager manager = getSessionManager();
        if (manager == null) {
            throw new IllegalStateException("PerfHttpSessionManager not registered in WebContext");
        }

        // Try to get existing session from session ID
        String sessionId = getRequestedSessionId();
        if (sessionId != null) {
            PerfHttpSession session = manager.getSession(sessionId);
            if (session != null && !session.isInvalid()) {
                return bindSession(session);
            }
        }

        if (!create) {
            return null;
        }

        // Create new session
        PerfHttpSession newSession = manager.createSession();
        bindSession(newSession);
        setSessionCookie(newSession);
        return newSession;
    }

    /** 绑定 session 到请求，并在首次真正持有 session 时注册响应完成后的持久化监听器。 */
    private PerfHttpSession bindSession(PerfHttpSession session) {
        request.getRequestContext().setAttribute(PerfHttpSessionManager.SESSION_ATTR_KEY, session);
        ensureSessionFlushListener();
        return session;
    }

    private void ensureSessionFlushListener() {
        if (sessionFlushListenerRegistered) {
            return;
        }
        WebServerHttpResponse response = getDelegateResponse();
        if (response == null) {
            return;
        }
        response.addWriteRespEventListener(new PerfHttpSessionManager.SessionFlushListener(request));
        sessionFlushListenerRegistered = true;
    }

    @Override
    public HttpSession getSession() {
        return getSession(true);
    }

    @Override
    public boolean isRequestedSessionIdFromCookie() {
        // 必须反映「id 是否来自客户端 Cookie」：getRequestedSessionId 的「回退新建会话 id」
        // 不能被当成 Cookie 来源，否则 encodeURL 的 Cookie 分支误判、URL 重写永不在纯 URL
        // 跟踪模式下生效（tracking-modes=url 会话跨请求丢失）。
        // 触发解析（若尚未解析）后直接读标志；解析结果已缓存，不再重复遍历 Cookie/URI。
        resolveClientSessionId();
        return requestedSessionIdFromCookie;
    }

    @Override
    public boolean isRequestedSessionIdFromURL() {
        // 与 isRequestedSessionIdFromCookie 同样的解析时机：先确保解析定源，再读缓存的来源标志
        resolveClientSessionId();
        return requestedSessionIdFromUrl;
    }

    @Override
    public boolean isRequestedSessionIdValid() {
        // Use cached session if available — avoids redundant storage lookup
        PerfHttpSession cached = getCachedSession();
        if (cached != null) {
            return !cached.isInvalid();
        }
        String sessionId = getRequestedSessionId();
        if (sessionId == null) {
            return false;
        }
        PerfHttpSessionManager manager = getSessionManager();
        if (manager == null) {
            return false;
        }
        PerfHttpSession session = manager.getSession(sessionId);
        if (session != null && !session.isInvalid()) {
            // Cache found session for subsequent getSession() calls
            bindSession(session);
            return true;
        }
        return false;
    }

    @Override
    public String changeSessionId() {
        PerfHttpSession session = (PerfHttpSession) getSession(false);
        if (session == null) {
            throw new IllegalStateException("changeSessionId failed: no session associated with this request");
        }
        PerfHttpSessionManager manager = getSessionManager();
        PerfHttpSession newSession = manager.changeSessionId(session);
        bindSession(newSession);
        setSessionCookie(newSession);
        return newSession.getId();
    }

    private void setSessionCookie(PerfHttpSession session) {
        // Servlet 规范 §7.1：effective tracking modes 不含 COOKIE 时不得下发会话 Cookie
        // （tracking-modes=url 纯 URL 重写），否则 URL 重写与 Cookie 双轨下发。
        try {
            jakarta.servlet.ServletContext sc = getServletContext();
            if (sc instanceof io.springperf.web.support.servlet.context.PerfServletContext
                    && !((io.springperf.web.support.servlet.context.PerfServletContext) sc)
                            .getEffectiveSessionTrackingModes().contains(SessionTrackingMode.COOKIE)) {
                return;
            }
        } catch (Exception ignored) {
            // 无法获取 ServletContext 时回退为下发 Cookie
        }
        HttpServletResponse resp = ServletAttribute.getResponse(request.getRequestContext());
        if (resp == null) {
            return;
        }
        PerfHttpSessionManager manager = getSessionManager();
        if (manager == null) {
            return;
        }
        Cookie sessionCookie = new Cookie(manager.getCookieName(), session.getId());
        sessionCookie.setPath(manager.getCookiePath());
        if (manager.getCookieDomain() != null) {
            sessionCookie.setDomain(manager.getCookieDomain());
        }
        sessionCookie.setMaxAge(manager.getCookieMaxAge());
        sessionCookie.setHttpOnly(manager.isCookieHttpOnly());
        boolean secure = manager.isCookieSecure();
        if (!secure && isForwardedHeadersTrusted(webContextOf(request))) {
            // 只有显式信任转发头时才看 X-Forwarded-Proto。默认策略是 NONE（不信任），
            // 此时必须忽略该头，否则任何客户端都能自行决定会话 Cookie 是否带 Secure
            // —— 那与 server.forward-headers-strategy 的默认语义（以及 Boot 在 NONE 下的行为）直接矛盾。
            String forwardedProto = request.getHeaders().getFirst("X-Forwarded-Proto");
            secure = "https".equalsIgnoreCase(forwardedProto);
        }
        sessionCookie.setSecure(secure);
        if (manager.getSameSite() != null && resp instanceof PerfHttpServletResponse) {
            ((PerfHttpServletResponse) resp).setSameSite(manager.getSameSite());
        }
        resp.addCookie(sessionCookie);
    }

    private static final String DEFAULT_SESSION_COOKIE_NAME = PerfHttpSessionManager.DEFAULT_SESSION_COOKIE_NAME;

    /**
     * 是否信任转发头：读 {@code server.forward-headers-strategy}，规则与 {@code NettyServerHttpRequest} 的判定保持一致（NONE / FALSE /
     * 空视为不信任，其它非空视为信任）。
     * <p>
     * <b>必须先 {@code trim()}</b>：{@code NettyServerHttpRequest#isForwardedHeadersEnabled} 是 trim 后比较的。若这里不 trim，配置写成
     * {@code " none "} 时两侧结论相反 —— 本类判为信任、Netty 侧判为不信任， 于是「会话 Cookie 是否带 Secure」这个安全判定会随调用点不同而翻转。
     * </p>
     */
    /** 取请求的 WebContext；不可得时返回 null（部分场景与测试桩如此）。 */
    @Nullable
    private static io.springperf.web.context.WebContext webContextOf(WebServerHttpRequest request) {
        return request == null ? null : request.getWebContext();
    }

    /**
     * 是否信任转发头（包级可见以便单测：「与 Netty 侧判定一致」这条性质必须能被测试锁定）。
     *
     * @param webContext
     *            可为 null；null 时按「不信任」处理（安全默认值）
     */
    static boolean isForwardedHeadersTrusted(io.springperf.web.context.WebContext webContext) {
        io.springperf.web.context.ApplicationProperties props = webContext == null ? null : webContext.getProps();
        String strategy = props == null ? null
                : props.get(io.springperf.web.context.PropertiesConstant.FORWARD_HEADERS_STRATEGY, null);
        if (strategy == null || strategy.trim().isEmpty()) {
            return false;
        }
        String s = strategy.trim();
        return !("NONE".equalsIgnoreCase(s) || "FALSE".equalsIgnoreCase(s));
    }

    private PerfHttpSession getCachedSession() {
        return request.getRequestContext().getAttribute(PerfHttpSessionManager.SESSION_ATTR_KEY);
    }

    protected PerfHttpSessionManager getSessionManager() {
        return request.getWebContext().getWebComponent(PerfHttpSessionManager.class);
    }

    // ===================== Security =====================

    private PerfHttpPrincipal getPrincipalFromSession() {
        HttpSession session = getSession(false);
        if (session == null) {
            return null;
        }
        return (PerfHttpPrincipal) session.getAttribute(PerfHttpSessionManager.PRINCIPAL_KEY);
    }

    @Override
    public String getRemoteUser() {
        PerfHttpPrincipal principal = getPrincipalFromSession();
        return principal != null ? principal.getName() : null;
    }

    @Override
    public Principal getUserPrincipal() {
        return getPrincipalFromSession();
    }

    @Override
    public boolean isUserInRole(String role) {
        if (role == null) {
            return false;
        }
        PerfHttpPrincipal principal = getPrincipalFromSession();
        return principal != null && principal.hasRole(role);
    }

    @Override
    public void login(String username, String password) throws ServletException {
        PerfHttpSessionManager manager = getSessionManager();
        if (manager == null) {
            throw new ServletException("PerfHttpSessionManager not registered in WebContext");
        }
        Authenticator authenticator = manager.getAuthenticator();
        if (authenticator == null) {
            throw new ServletException("No Authenticator registered: define an Authenticator bean to enable login()");
        }
        Principal principal = authenticator.authenticate(username, password);
        if (principal == null) {
            throw new ServletException("Login failed for user: " + username);
        }
        PerfHttpPrincipal perfPrincipal = (principal instanceof PerfHttpPrincipal) ? (PerfHttpPrincipal) principal
                : new PerfHttpPrincipal(principal.getName());
        // 会话固定防护：登录成功后必须轮换 Session ID，防止攻击者预置的 session 在认证后继续有效
        getSession(true);
        changeSessionId();
        HttpSession session = getSession(false);
        session.setAttribute(PerfHttpSessionManager.PRINCIPAL_KEY, perfPrincipal);
    }

    @Override
    public void logout() throws ServletException {
        PerfHttpSessionManager manager = getSessionManager();
        if (manager == null) {
            return;
        }
        HttpSession session = getSession(false);
        if (session != null) {
            session.removeAttribute(PerfHttpSessionManager.PRINCIPAL_KEY);
        }
    }

    @Override
    public boolean authenticate(HttpServletResponse response) throws IOException {
        if (getPrincipalFromSession() != null) {
            return true;
        }
        response.setHeader("WWW-Authenticate", "Basic realm=\"spring-perf-web\"");
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
        return false;
    }

    // ===================== InputStream =====================

    static class NettyServletInputStream extends ServletInputStream {
        private final InputStream in;

        NettyServletInputStream(InputStream in) {
            this.in = in;
        }

        @Override
        public boolean isFinished() {
            try {
                return in.available() <= 0;
            } catch (IOException e) {
                return true;
            }
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException("Non-blocking IO is not supported");
        }

        @Override
        public int read() throws IOException {
            return in.read();
        }
    }

    static class HttpHeaderDateParser {
        private static final DateTimeFormatter RFC_1123_FORMAT = DateTimeFormatter.RFC_1123_DATE_TIME
                .withLocale(Locale.US).withZone(ZoneId.of("GMT"));
        // RFC 850/1036 使用两位年份：按固定 50 年窗口解释（50-99 → 19xx，00-49 → 20xx）。
        // 规范的窗口相对当前年份，但静态 formatter 无法动态化（请求路径不应产生临时对象）。
        // ofPattern("yy") 会把 70 解析成 2070，与文本中的 DayOfWeek 冲突导致整条解析失败。
        private static final DateTimeFormatter RFC_1036_FORMAT = new DateTimeFormatterBuilder()
                .appendPattern("EEEE, dd-MMM-").appendValueReduced(ChronoField.YEAR, 2, 2, 1950)
                .appendPattern(" HH:mm:ss zzz").toFormatter(Locale.US).withZone(ZoneId.of("GMT"));
        private static final DateTimeFormatter ASCTIME_FORMAT = DateTimeFormatter
                .ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.US).withZone(ZoneId.of("GMT"));
        private static final DateTimeFormatter[] FORMATS = { RFC_1123_FORMAT, RFC_1036_FORMAT, ASCTIME_FORMAT };

        public static long parseDate(String value) {
            if (value == null) {
                return -1L;
            }
            for (DateTimeFormatter formatter : FORMATS) {
                try {
                    return Instant.from(formatter.parse(value)).toEpochMilli();
                } catch (DateTimeParseException ignored) {
                }
            }
            // Servlet 规范：日期头存在但无法按 RFC 1123/1036/asctime 解析时必须显式失败，
            // 不能回退成 -1（-1 的语义是「头不存在」，会掩盖上游协议错误）。
            throw new IllegalArgumentException("Cannot parse date header value: " + value);
        }
    }
}
