package io.springperf.web.support;

import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.filter.DispatcherType;
import io.springperf.web.core.interceptor.HandlerInterceptor;
import io.springperf.web.core.mapping.MappingResult;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.http.WebServerHttpResponseWrapper;
import io.springperf.web.http.WriteRespEventListener;
import org.springframework.http.HttpHeaders;
import io.springperf.web.support.servlet.ForwardWebServerHttpRequest;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import io.springperf.web.support.servlet.session.PerfHttpSession;
import io.springperf.web.support.servlet.session.PerfHttpSessionManager;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.Ordered;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

import java.io.IOException;
import java.util.List;

public class SupportDispatcherHandler extends DispatcherHandler {

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 30000;
    }

    @Override
    protected boolean initContextHolders(WebServerHttpRequest req, WebServerHttpResponse resp) {
        boolean init = super.initContextHolders(req, resp);
        ServletRequestAttributes requestAttributes = buildRequestAttributes(req, resp);
        RequestContextHolder.setRequestAttributes(requestAttributes, this.threadContextInheritable);
        // 在响应写入完成后持久化 session，同步/异步请求均走此路径
        resp.addWriteRespEventListener(new SessionFlushListener(req));
        return init || requestAttributes != null;
    }

    @Override
    protected void removeContextHolders(WebServerHttpRequest req, WebServerHttpResponse resp) {
        super.removeContextHolders(req, resp);
        RequestContextHolder.resetRequestAttributes();
    }

    protected ServletRequestAttributes buildRequestAttributes(WebServerHttpRequest req, WebServerHttpResponse resp) {
        ServletAdapterContext adapterContext = ServletAttribute.getAdapterContext(req, resp);
        return new ServletRequestAttributes(adapterContext.getRequest(), adapterContext.getResponse());
    }

    @Override
    public String getComponentName() {
        return DispatcherHandler.class.getSimpleName();
    }

    /**
     * 将请求转发到指定路径，重新走映射和 dispatch，<b>不执行任何 filter 链</b>（含 REQUEST 过滤）。
     * <p>
     * 仅供「只做重映射、不参与派发语义」的调用方使用；Servlet 侧的 {@code RequestDispatcher#forward}、异步 {@code AsyncContext#dispatch}
     * 一律走带派发类型的重载，否则 FORWARD / ASYNC 映射的 filter 会被跳过。 注意这与「REQUEST 链内直达」不同：REQUEST 链是原始请求的
     * filter，属于该请求本身，不能因一次内部重映射而跳过。
     * </p>
     */
    public void forward(WebServerHttpRequest req, WebServerHttpResponse resp, String forwardPath) {
        forward(req, resp, forwardPath, null);
    }

    /**
     * 将请求转发到指定路径，重新走映射和 dispatch，并按 {@code dispatchType} 执行对应派发类型的 filter 链。
     *
     * @param dispatchType
     *            本次派发的类型；{@code null} 表示不执行嵌套 filter 链
     */
    public void forward(WebServerHttpRequest req, WebServerHttpResponse resp, String forwardPath,
            DispatcherType dispatchType) {
        dispatchNested(req, resp, forwardPath, dispatchType, false);
    }

    /**
     * 将请求包含到指定路径，目标 handler 的输出追加到当前响应 body，不执行嵌套 filter 链。
     * <p>
     * 同 {@link #forward(WebServerHttpRequest, WebServerHttpResponse, String)}：Servlet 侧的
     * {@code RequestDispatcher#include} 走带派发类型的重载，才能让 INCLUDE 映射的 filter 生效。
     * </p>
     */
    public void include(WebServerHttpRequest req, WebServerHttpResponse resp, String includePath) {
        include(req, resp, includePath, null);
    }

    /**
     * 将请求包含到指定路径，目标 handler 的输出追加到当前响应 body，并按 {@code dispatchType} 执行对应派发类型的 filter 链。
     */
    public void include(WebServerHttpRequest req, WebServerHttpResponse resp, String includePath,
            DispatcherType dispatchType) {
        dispatchNested(req, resp, includePath, dispatchType, true);
    }

    /**
     * 嵌套派发的公共骨架：换映射 → 清空拦截器缓存 → 派发 → 在 finally 里逐项还原。
     * <p>
     * 需要成对保存/还原的请求级状态共四类，漏一项就会把内层目标「泄漏」给外层：
     * </p>
     * <ul>
     * <li>{@link MappingResult}：外层 handler 的映射（含 {@code PathMappingContext} 派生的一切）；</li>
     * <li>405 / 预检候选数组（{@link PathMappingContext#getMatchPathMappingContexts}）：目标路径的 router 会覆写它；</li>
     * <li>拦截器列表缓存：{@code wrappedReq} 委托同一个 request context，不清空则内层复用外层的列表；</li>
     * <li>{@link LocaleContextHolder} / {@link RequestContextHolder}：内层会重设 ThreadLocal。</li>
     * </ul>
     * <p>
     * 异步是唯一例外：内层派发若在交棒前 {@code startAsync()}，异步重放晚于本方法的 finally 执行，靠 {@code PerfAsyncWebRequest#captureDispatchState} 在
     * {@code doHandle} 里另存快照，与此处的还原互不干扰。
     * </p>
     *
     * @param include
     *            {@code true} 走 include 语义（响应包装成「阻止 flush」）
     */
    private void dispatchNested(WebServerHttpRequest req, WebServerHttpResponse resp, String path,
            DispatcherType dispatchType, boolean include) {
        ForwardWebServerHttpRequest wrappedReq = new ForwardWebServerHttpRequest(req, path);
        // mapping() 内部会写入 MappingResult，必须在其之前保存外层值，否则 finally 会把目标映射留在外层请求上
        MappingResult previousResult = MappingResult.get(req);
        PathMappingContext[] previousPathMatched = PathMappingContext.getMatchPathMappingContexts(req);
        MappingResult newResult = mappingRegistry.mapping(wrappedReq);
        MappingResult.set(wrappedReq, newResult);
        WebServerHttpResponse targetResp = include ? new IncludeResponseWrapper(resp) : resp;
        LocaleContext savedLocale = LocaleContextHolder.getLocaleContext();
        ServletRequestAttributes savedRequest = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        // 拦截器列表按 request context 缓存，而 wrappedReq 委托同一 context：不清缓存会让内层
        // preHandle/postHandle/afterCompletion 复用外层的列表，目标 handler 的拦截器永远不执行。
        // 换成 null 表示「按新 MappingResult 重新解析」；返回后换回外层列表，供外层 postHandle/afterCompletion 使用。
        List<HandlerInterceptor> previousInterceptors = interceptorRegistry.swapInterceptors(req, null);
        try {
            dispatchThroughFilters(wrappedReq, targetResp, newResult, dispatchType);
        } finally {
            MappingResult.set(wrappedReq, previousResult);
            PathMappingContext.setMatchPathMappingContexts(wrappedReq, previousPathMatched);
            interceptorRegistry.swapInterceptors(req, previousInterceptors);
            if (savedLocale != null) {
                LocaleContextHolder.setLocaleContext(savedLocale, this.threadContextInheritable);
            } else {
                LocaleContextHolder.resetLocaleContext();
            }
            if (savedRequest != null) {
                RequestContextHolder.setRequestAttributes(savedRequest, this.threadContextInheritable);
            } else {
                RequestContextHolder.resetRequestAttributes();
            }
        }
    }

    /** 按传入的派发类型执行 filter 链；{@code null} 或 REQUEST 时保持原有的直达 handler 行为。 */
    private void dispatchThroughFilters(WebServerHttpRequest req, WebServerHttpResponse resp, MappingResult result,
            DispatcherType type) {
        if (type == null || type == DispatcherType.REQUEST || webFilterRegistry == null) {
            handleAfterFilter(req, resp, result);
            return;
        }
        try {
            webFilterRegistry.doFilter(req, resp, type);
        } catch (Throwable ex) {
            // 与 DispatcherHandler.handleWithFilter 对称：filter 抛异常时 handler 未执行，
            // handleAfterFilter 不会初始化上下文，这里必须补齐异常处理与 afterCompletion / 事件 / flush。
            boolean initContext = initContextHolders(req, resp);
            try {
                handleException(ex, req, resp);
                finishFilterException(req, resp, result, ex);
            } finally {
                if (initContext) {
                    removeContextHolders(req, resp);
                }
            }
        }
    }

    /**
     * 阻止 flush 的响应包装器，用于 {@link #include}，防止目标 handler 的 flush 刷新原始响应。
     */
    private static class IncludeResponseWrapper extends WebServerHttpResponseWrapper {

        private final HttpStatusCode originalStatus;

        IncludeResponseWrapper(WebServerHttpResponse response) {
            super(response);
            this.originalStatus = response.getStatus();
        }

        @Override
        public boolean isHandled() {
            return false;
        }

        @Override
        public void flush() throws IOException {
        }

        @Override
        public void flush(boolean chunked) throws IOException {
        }

        @Override
        public void flushChunked() throws IOException {
            // include 目标不得提交外层响应（同 flush() 屏蔽）：否则外层尚未写完的内容
            // 被迫以 chunked 提交，外层后续写入与最终响应都会错乱
        }

        @Override
        public void endStream() {
        }

        @Override
        public void setBeforeCommit(Runnable callback) {
            // 不得顶替外层已注册的提交前回调（外层 Writer 编码缓冲依赖它刷入响应体）
        }

        @Override
        public boolean setHandled() {
            return false;
        }

        @Override
        public void setStatusCode(HttpStatusCode statusCode) {
        }

        @Override
        public void sendError(HttpStatus statusCode) {
        }

        @Override
        public void sendError(HttpStatus statusCode, String message) {
        }

        @Override
        public HttpStatusCode getStatus() {
            return originalStatus;
        }

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }
    }

    /**
     * 在响应写入完成/失败时持久化 session。 通过 {@link WriteRespEventListener} 接入 Netty 的 ChannelFuture 回调， 确保在 同步/异步/流式
     * 场景下均在正确的生命周期点执行。
     */
    private static class SessionFlushListener implements WriteRespEventListener {

        private final WebServerHttpRequest request;

        SessionFlushListener(WebServerHttpRequest request) {
            this.request = request;
        }

        @Override
        public void completeSuccessCallback() {
            flushSession();
        }

        @Override
        public void completeErrorCallback(Throwable throwable) {
            // 响应写入失败，仍更新 lastAccessedTime 防止 session 过早过期
            flushSession();
        }

        private void flushSession() {
            PerfHttpSession session = request.getRequestContext().getAttribute(PerfHttpSessionManager.SESSION_ATTR_KEY);
            if (session == null || session.isInvalid()) {
                return;
            }
            PerfHttpSessionManager manager = request.getWebContext().getWebComponent(PerfHttpSessionManager.class);
            if (manager != null) {
                // 本方法运行在 Netty 写完成回调（EventLoop 线程）：阻塞型存储由 manager 转到后台线程，
                // 否则一次会话序列化 + 落盘会卡住该 EventLoop 上的所有连接。
                manager.saveSessionAfterResponse(session);
            }
        }
    }
}
