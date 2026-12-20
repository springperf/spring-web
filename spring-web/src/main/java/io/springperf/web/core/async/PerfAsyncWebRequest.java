package io.springperf.web.core.async;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.springframework.http.server.ServerHttpAsyncRequestControl;
import org.springframework.web.context.request.async.AsyncWebRequest;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.interceptor.HandlerInterceptor;
import io.springperf.web.core.mapping.MappingResult;
import io.springperf.web.core.metrics.NoOpWebMetrics;
import io.springperf.web.core.metrics.WebMetrics;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.http.WriteRespEventListener;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class PerfAsyncWebRequest extends PerfNativeWebRequest
        implements AsyncWebRequest, WriteRespEventListener, ServerHttpAsyncRequestControl {

    public static final RuntimeException DEFAULT_WRITE_ERROR_EXCEPTION = new DefaultWriteErrorException();
    private static final Object RESULT_NONE = new Object();
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    /** 异步持有者是否仍持有入站请求引用（startAsync 时 +1，写终结时 -1；见 releaseRequestOnce）。 */
    private final AtomicBoolean requestRefHeld = new AtomicBoolean(false);

    /**
     * 连接是否已断开（断连回调置位，仅置位不复位）。
     * <p>
     * <b>必须粘性</b>：{@link #releaseOnConnectionClose()} 可能早于 {@link #startAsync()} 到达——此时 {@code state} 还是 {@code
     * NEW}，那次 CAS 失败、也没有引用可归还，什么都没做；若不留标记，随后的 {@code startAsync} 会把一个「已经断开的请求」正常启动起来， 从此再没有任何回调能终结它。
     * </p>
     */
    private volatile boolean connectionClosed;

    /**
     * 本请求所属 context 的计量组件，**懒解析**（首次用到时才查容器，解析结果缓存在此）。
     * <p>
     * 懒解析不是可选项：既有单测锁定了「无操作路径不触碰 {@link WebContext}」这一契约 —— {@code dispatch()} 在未启动 / 已完成时直接返回， 连 dispatcher handler
     * 都不查。构造期解析会破坏它（实测 3 个用例 {@code NeverWantedButInvoked}）。异步生命周期的两个端点（{@code startAsync} /
     * {@code releaseRequestOnce}）都只在异步路径上，故解析也只发生在那条路径上 —— 同步热路径依旧零触碰。
     * </p>
     * <p>
     * 在飞计数落在这里，而不再是全局静态字段：全局字段把「归零」变成整个 JVM 的不变量，任何别的 context 的残留都会污染断言（实测：整仓 {@code clean test} 下 28 条级联误报 /
     * 422.5s）。默认装配是 {@link NoOpWebMetrics}，两个钩子都是空实现 → 不装计量时零开销。volatile：写入方可能是业务线程 （startAsync），读取方可能是 EventLoop（写回调里的
     * releaseRequestOnce）。
     * </p>
     */
    private volatile WebMetrics metrics;

    private WebMetrics metrics() {
        WebMetrics resolved = this.metrics;
        if (resolved == null) {
            resolved = resolveMetrics(request);
            this.metrics = resolved;
        }
        return resolved;
    }

    /**
     * 错误处理是否正在进行。**有意非 volatile**：读方只经 {@link #completeErrorCallback} → 写 future listener 在 EventLoop
     * 执行（{@code NettyServerHttpResponse.addRespEventListener}），而写方在此之前必有一次 {@code ctx.writeAndFlush}——Netty 对非
     * EventLoop 调用线程会 {@code safeExecute} 提交写任务， 「任务提交」本身即 happens-before（JLS 17.4.5）。写方自身就是 EventLoop 时（超时路径）则同线程读写。
     * <p>
     * <b>若将来出现不经写 future listener 而直接触发 errorHandler 的新路径，必须先给该字段补 volatile</b>， 否则 EventLoop
     * 侧可能长期读到过期值（错误处理被重复触发或整个跳过）。
     * </p>
     */
    protected boolean errorHandlingInProgress;
    /**
     * 超时是否已宣告到点（见 {@link #claimTimeoutResult()}）。**非 volatile**：写入与读取都在 {@code synchronized (this)} 内（与
     * {@link #concurrentResult} 同一把锁），无需额外可见性。
     */
    private boolean timeoutClaimed;
    private long timeoutMillis = -1;
    /**
     * 结果槽：非 RESULT_NONE 即已被并发 dispatch 抢占写入。
     * <p>
     * <b>发布边是 {@code state} 的 CAS，而不是 {@code synchronized(this)}</b>：写入确实在锁内，但读取发生在 {@link #dispatch()} 的
     * {@code state.compareAndSet(ASYNC_STARTED, DISPATCHED)} 之后（volatile 读 → 写入对读取线程可见）。同一依据也记在
     * {@code spotbugs-exclude.xml}。 改动此处时不要削弱那次 CAS：它同时承担互斥与可见性。
     * </p>
     */
    private Object concurrentResult = RESULT_NONE;
    /**
     * 异步结果链的 filter 游标。只存在于异步请求上（同步请求根本不创建本对象），与 REQUEST 主链的 {@code filterIndex} 彻底隔离。 非 volatile：读写都在异步派发线程上，跨线程交接由
     * {@link #dispatch()} 的 state CAS 建立 happens-before。
     */
    private int asyncFilterIndex;
    /**
     * 异步请求起始时间戳，供端到端耗时统计。**只在异步分支写入**（见 DispatcherHandler#doHandle），同步请求不占这个字段。 用 primitive + 独立标志而非
     * {@code Long}：避免每次异步记录多一次装箱，且「未记录」有明确布尔语义。
     */
    private long metricsStartNanos;
    private volatile boolean metricsStartRecorded;

    /**
     * 交棒给异步的那次派发所使用的 mapping 与拦截器列表（见 {@link #captureDispatchState(MappingResult, List)}）。
     * <p>
     * 异步重放发生在嵌套派发（forward / include）return <b>之后</b>：那时请求级状态已被外层还原，重放若重新读请求属性， 目标 handler 的映射与拦截器已经丢了——返回值会按外层 handler
     * 解析，目标拦截器收不到 afterCompletion。故在交棒时快照， 重放时套用、结束后还原。字段 volatile：写入方是启动异步的业务线程，读取方是异步派发线程。
     * </p>
     */
    private volatile MappingResult dispatchMapping;
    private volatile List<HandlerInterceptor> dispatchInterceptors;
    private volatile boolean dispatchStateCaptured;

    // 以下回调字段统一 volatile：写入方是业务线程（注册钩子 / 启动异步），读取方是 EventLoop
    // （写回调、超时任务、断连回调）。二者之间没有同步点，普通字段会让 EventLoop 侧读到 null
    // 而静默跳过回调——表现为超时不生效、错误不被记录、异步完成时到不了 completionHandler。
    private volatile Runnable timeoutHandler;
    private volatile Consumer<Throwable> errorHandler;
    private volatile Runnable completionHandler;
    private volatile Consumer<Throwable> writeCallbackHandler;
    private volatile Runnable asyncReadyCallback;

    protected PerfAsyncWebRequest(WebServerHttpRequest request, WebServerHttpResponse response) {
        super(request, response);
    }

    /**
     * 取本 context 的计量组件；取不到就退化为 {@link NoOpWebMetrics#INSTANCE}（而不是 null）——单元测试的请求替身 没有
     * WebContext，而「计量缺失」不该让异步路径出异常。用只读的 {@code getWebComponent} 而非
     * {@code getWebComponentWithDefault}：后者会**注册**默认实现，那是启动期该做的事，不是每请求该做的。
     */
    private static WebMetrics resolveMetrics(WebServerHttpRequest request) {
        WebContext webContext = request.getWebContext();
        if (webContext == null) {
            return NoOpWebMetrics.INSTANCE;
        }
        WebMetrics component = webContext.getWebComponent(WebMetrics.class);
        return component != null ? component : NoOpWebMetrics.INSTANCE;
    }

    public boolean isErrorHandlingInProgress() {
        return errorHandlingInProgress;
    }

    public void startAsyncProcessing() {
        synchronized (this) {
            this.concurrentResult = RESULT_NONE;
            this.errorHandlingInProgress = false;
        }
        this.startAsync();
    }

    public void setConcurrentResultAndDispatch(Object result) {
        synchronized (this) {
            // timeoutClaimed：超时已到点，此后到达的任务结果一律丢弃 —— 见 claimTimeoutResult()。
            if (this.concurrentResult != RESULT_NONE || this.timeoutClaimed) {
                return;
            }
            this.concurrentResult = result;
            this.errorHandlingInProgress = (result instanceof Throwable);
        }
        dispatchIfNotComplete();
    }

    /**
     * 超时路径抢占用结果槽。**必须在超时拦截器链之前调用**。
     * <p>
     * 为什么需要「先占位」：{@code CallableInterceptorChain#triggerAfterTimeout} 第一件事是
     * {@code taskFuture.cancel(true)}——被中断的任务线程会立刻带着 {@code InterruptedException} 走
     * {@link #setConcurrentResultAndDispatch}，与超时线程竞写结果槽。谁先写谁赢，而刚被中断的 任务线程几乎总是更快，于是本该 503 的超时被降级成任务侧的
     * 500。占位把这个竞态变成确定性顺序： <b>超时到点之后</b>到达的任务结果一律丢弃，到点之前到达的仍然有效（先到先得不变）。
     * </p>
     * <p>
     * {@code state} 已不在 ASYNC_STARTED（已 dispatch / 已完结）时不占位：此时没有可写的结果槽。
     * </p>
     *
     * @return {@code true} 表示占位成功，后续须用 {@link #setTimeoutResultAndDispatch} 写入超时结果； {@code false}
     *         表示任务结果已先占位（超时是迟到方），调用方应直接放弃
     */
    public boolean claimTimeoutResult() {
        synchronized (this) {
            if (this.concurrentResult != RESULT_NONE || this.isAsyncComplete()) {
                return false;
            }
            this.timeoutClaimed = true;
            return true;
        }
    }

    /**
     * 写入超时结果并 dispatch：唯一被允许在超时占位之后落地的入口。
     * <p>
     * 与 {@link #setConcurrentResultAndDispatch} 的差别仅在于不受超时占位拦截（否则超时结果自己也写不进去）， 先到先得与「已完成不分发」的语义完全一致。
     * </p>
     */
    public void setTimeoutResultAndDispatch(Object result) {
        synchronized (this) {
            if (this.concurrentResult != RESULT_NONE) {
                return;
            }
            this.concurrentResult = result;
            this.errorHandlingInProgress = (result instanceof Throwable);
        }
        dispatchIfNotComplete();
    }

    private void dispatchIfNotComplete() {
        if (this.isAsyncComplete()) {
            return;
        }
        this.dispatch();
    }

    /**
     * 读取本请求的并发结果，供异步结果链的固定末端使用。
     * <p>
     * <b>只允许在 {@link #dispatch()} 的 {@code state} CAS 成功之后调用</b>：那次 CAS 是结果槽的发布边（见 {@link #concurrentResult}
     * 字段注释），更早读可能看不到业务线程/超时线程写入的结果。异步结果链正是由 {@code dispatch()} 进入的，故该前提恒成立。
     * </p>
     */
    public Object getConcurrentResult() {
        return this.concurrentResult;
    }

    /** 异步结果链的索引推进（每次派发前须先 {@link #resetAsyncFilterIndex()}）。 */
    public int getAsyncFilterIndexAndIncrement() {
        return this.asyncFilterIndex++;
    }

    /** 复位异步结果链游标；与 REQUEST 主链游标互不干扰。 */
    public void resetAsyncFilterIndex() {
        this.asyncFilterIndex = 0;
    }

    public void setMetricsStartNanos(long start) {
        this.metricsStartNanos = start;
        this.metricsStartRecorded = true;
    }

    public boolean hasMetricsStart() {
        return this.metricsStartRecorded;
    }

    public long getMetricsStartNanos() {
        return this.metricsStartNanos;
    }

    /**
     * 交棒给异步时快照「本次派发实际使用的 mapping 与拦截器列表」。两个参数均允许 {@code null}，语义为「该项不覆盖」。
     *
     * @param mapping
     *            本次派发命中的映射
     * @param interceptors
     *            本次派发 preHandle 解析出的拦截器列表
     */
    public void captureDispatchState(MappingResult mapping, List<HandlerInterceptor> interceptors) {
        this.dispatchMapping = mapping;
        // 交棒快照必须独立于请求级可变拦截器列表；异步阶段只读共享这份不可变副本。
        this.dispatchInterceptors = interceptors == null ? null : List.copyOf(interceptors);
        this.dispatchStateCaptured = true;
    }

    /** 是否做过派发状态快照（未交棒、或异步由 filter 直接启动时可能没有）。 */
    public boolean hasDispatchState() {
        return this.dispatchStateCaptured;
    }

    /** 快照的映射；{@code null} 表示异步重放沿用请求上当前的映射。 */
    public MappingResult getDispatchMapping() {
        return this.dispatchMapping;
    }

    /** 快照的拦截器列表；{@code null} 表示异步重放按当前映射重新解析。 */
    public List<HandlerInterceptor> getDispatchInterceptors() {
        List<HandlerInterceptor> interceptors = this.dispatchInterceptors;
        return interceptors == null ? null : List.copyOf(interceptors);
    }

    @Override
    public void startAsync() {
        if (!state.compareAndSet(State.NEW, State.ASYNC_STARTED)) {
            throw new IllegalStateException("Async already started");
        }
        if (isConnectionGone()) {
            // 客户端在异步真正开始前就走了：成功/失败两条写回调都不会再发生，
            // 断连回调也已经用过它唯一的机会（见 connectionClosed 的注释）。
            // 此时若照常 acquire，持有者、响应与被 acquire 的入站缓冲会组成一个
            // 没有外部根的环 —— 计数永远停在 1，缓冲要等 GC 才被 Netty 判为泄漏。
            // 直接按「已终结」入账：不持有引用、不上报在飞，后续写入各自失败并被忽略。
            state.set(State.COMPLETED);
            log.debug("async start skipped: connection already closed");
            return;
        }
        // 异步持有者诞生：CAS 成功保证只执行一次。异步阶段若读请求体（大 body 为 content 的
        // duplicate 共享视图）依赖入站 buf 存活，故在此 acquire，由 releaseRequestOnce() 归还。
        request.acquire();
        requestRefHeld.set(true);
        metrics().asyncLifecycleStarted();
        // 二次检查：断连回调可能恰好落在上面几行之间——那时它读到的 requestRefHeld 还是 false，
        // 不会替我们归还，于是标记置位后就再没有第二次机会。先发布持有标记再复查，
        // 两侧各自带 CAS 守卫，最终恰好归还一次（先 +1 后 -1，计数净额不变）。
        if (isConnectionGone()) {
            state.set(State.COMPLETED);
            releaseRequestOnce();
            return;
        }
        response.addWriteRespEventListener(this);
    }

    /**
     * 连接是否已不可写：优先用粘性标记（断连回调先到），否则直接问底层连接（回调还没轮到、channel 已关闭）。
     */
    private boolean isConnectionGone() {
        return connectionClosed || request.isConnectionClosed();
    }

    /**
     * 异步持有者退场（幂等，仅一次）：入站请求引用 -1。
     * <p>
     * 只在响应【写终结】回调里调用（{@code completeSuccessCallback}/{@code completeErrorCallback}）： 写完成时响应已提交，请求释放触发的
     * {@code resp.release()} 为空操作；写失败时响应永无提交机会， 恰好兜底释放其未提交 buf。
     * </p>
     * <p>
     * <b>但「写终结」不是必然发生的</b>：连接在写入前就已断开时既没有 future 也没有断连回调的第二次机会， 于是有了 {@link #completeWithoutWrite()}（流式发送器在无对端时显式调用）与
     * {@link #startAsync()} 里的断连预检。改动释放路径时请同时看这两处——把「一定会写」当成前提会直接漏掉整个请求体大小的缓冲。
     * </p>
     * <p>
     * <b>切勿</b>在 {@code writeStreamSuccessCallback} 等【逐 chunk】回调里调用——那是每帧触发。
     * </p>
     */
    private void releaseRequestOnce() {
        if (requestRefHeld.compareAndSet(true, false)) {
            request.release();
            metrics().asyncLifecycleCompleted();
        }
    }

    /**
     * 连接在响应写出前关闭（客户端中断）时由 NettyHttpHandler 调用：异步持有者退场。
     * <p>
     * 覆盖「空闲流 / 未完成异步被直接断连」——此时既不写 {@code LastHttpContent}（无 completeSuccessCallback），也没有 chunk 写失败（无
     * completeErrorCallback / writeStreamErrorCallback）；若不在此退场，入站 buf 要等请求对象被 GC 才释放。
     * </p>
     * <p>
     * 只做生命周期清理，<b>不</b>触发业务 errorHandler（客户端中断不是业务错误，避免日志/指标噪声）。 释放时其他持有者（业务池任务那一次 acquire）仍持有各自引用，故正在读 body 的线程不受影响。
     * </p>
     */
    /**
     * 连接断开（客户端消失）时的取消钩子：供上游订阅（reactive）/长任务在断连时主动退场。
     * <p>
     * 用 {@link AtomicReference} 而非 volatile 字段：注册方是业务线程（reactive 订阅建立时），执行方是 EventLoop（断连回调）。 除了可见性，这里还需要「取出并清空」是原子的 ——
     * 原先的 {@code 读 → 判非空 → 置 null} 三步在并发断连信号下 会让两个线程同时读到同一个 handler 并各跑一次。
     * </p>
     */
    private final AtomicReference<Runnable> connectionCloseHandler = new AtomicReference<>();

    /**
     * 注册「客户端断连」钩子。
     * <p>
     * 为什么需要独立钩子：写入回调（{@code addWriteCallbackHandler}）只在【下一次投递失败】时 触发；若源在断连后不再投递（长轮询挂住、DB 游标等待），就永远不会取消 →
     * 每个断连客户端都会留下一个仍在运行的源。断连本身必须能作为取消信号。
     * </p>
     */
    public void addConnectionCloseHandler(Runnable handler) {
        this.connectionCloseHandler.set(handler);
    }

    public void releaseOnConnectionClose() {
        // 先置粘性标记：本方法可能早于 startAsync 到达（state 还是 NEW，CAS 与 release 都无事可做），
        // 只靠它们会漏掉「断连后才开始的异步」，由 startAsync 读此标记兜住。
        this.connectionClosed = true;
        state.compareAndSet(State.ASYNC_STARTED, State.COMPLETED);
        // 原子取出并清空：无论多少个断连信号并发到达，钩子至多执行一次
        Runnable handler = this.connectionCloseHandler.getAndSet(null);
        if (handler != null) {
            try {
                handler.run();
            } catch (Throwable ignored) {
                // 断连清理路径：钩子自身异常不得影响后续引用归零
            }
        }
        releaseRequestOnce();
    }

    /**
     * 流式发送器「已无对端可写」时的显式终结：只做生命周期收尾，不再尝试任何写入。
     * <p>
     * 为什么必须显式调用：流正常/异常收尾原本依赖「写一个 {@code LastHttpContent}，由它的 future 回调归还引用」， 断连路径再依赖 {@code channel.close()
     * → channelInactive} 兜底。连接在流结束前就已断开时这两条都不成立—— 写入根本不会发生（没有 future），close() 也不会再触发一次
     * {@code channelInactive}，持有者就永远留着。
     * </p>
     * <p>
     * 幂等：{@code state} 已为 COMPLETED 时直接返回，避免 completionHandler 被重复触发。
     * </p>
     */
    public void completeWithoutWrite() {
        if (state.getAndSet(State.COMPLETED) == State.COMPLETED) {
            return;
        }
        releaseRequestOnce();
        if (completionHandler != null) {
            completionHandler.run();
        }
    }

    /**
     * 「更短时限生效」：异步超时（{@code spring.mvc.async.request-timeout}）与响应超时（{@code server.http.timeout}）取更短者。
     * <p>
     * 到点时仍执行<b>异步</b>超时处理器（{@link #timeoutHandler}）——异步请求以 503 收尾（Spring 语义），而不是响应超时的 504（异步挂起时响应已标记 handled，504
     * 的写出会被拒绝）。若只装配异步超时，较短的 {@code server.http.timeout} 会被它顶掉 （{@code BaseWebServerHttpResponse#setTimeout}
     * 会先取消旧定时器再装新的）， 「更短时限生效」这条契约就破了：CI 上表现为 1s 的响应超时没生效、2.5s 的迟到结果拿走了 200。
     * </p>
     * <p>
     * {@code server.http.timeout <= 0} 表示不限制，不参与比较。
     * </p>
     */
    private long effectiveAsyncTimeoutMillis() {
        WebContext webContext = request != null ? request.getWebContext() : null;
        if (webContext == null || webContext.getProps() == null) {
            return timeoutMillis;
        }
        long httpMillis = webContext.getProps().getHttpTimeoutMillis();
        return httpMillis > 0 && httpMillis < timeoutMillis ? httpMillis : timeoutMillis;
    }

    public void scheduleTimeoutIfNeeded() {
        if (timeoutMillis <= 0 || timeoutHandler == null) {
            return;
        }
        if (state.get() != State.ASYNC_STARTED) {
            return;
        }
        response.setTimeout(() -> {
            if (state.get() != State.ASYNC_STARTED) {
                return;
            }
            if (timeoutHandler != null) {
                timeoutHandler.run();
            }
        }, effectiveAsyncTimeoutMillis());
    }

    @Override
    public void dispatch() {
        if (!state.compareAndSet(State.ASYNC_STARTED, State.DISPATCHED)) {
            return;
        }
        DispatcherHandler dispatcherHandler = request.getWebContext().getDispatcherHandler();
        // 结果就在本对象上（且已通过 WEB_ASYNC_REQUEST_ATTRIBUTE 绑定到 request），异步链末端自行读取，无需再传参
        dispatcherHandler.asyncDispatch(request, response);
    }

    /**
     * Servlet 原生 {@code AsyncContext.dispatch(path)} 的生命周期收尾。
     * <p>
     * 与 {@link #dispatch()} 的区别：那条路径要把 {@code concurrentResult} 交给框架异步结果链写回，本方法只结束框架侧的异步状态并归还持有者， 目标响应由
     * {@code SupportDispatcherHandler.forward} 走普通同步 handler 写出。 若漏掉这次状态推进，目标 handler 收尾时 {@link #isAsyncStarted()} /
     * {@link #isAsyncDispatched()} 仍为 true，{@code DispatcherHandler#flushResponse} 会跳过 {@code endStream()}，客户端挂到读超时。
     * </p>
     * <p>
     * 幂等：非 {@code ASYNC_STARTED}（重复 dispatch、或已由结果链收尾）时直接返回；引用归还有 {@code requestRefHeld} 守卫。
     * </p>
     */
    public void completeServletDispatch() {
        if (!state.compareAndSet(State.ASYNC_STARTED, State.COMPLETED)) {
            return;
        }
        releaseRequestOnce();
    }

    @Override
    public void setTimeout(Long timeout) {
        this.timeoutMillis = timeout != null ? timeout : -1;
    }

    @Override
    public void completeErrorCallback(Throwable throwable) {
        state.set(State.COMPLETED);
        releaseRequestOnce();
        if (errorHandler != null) {
            errorHandler.accept(throwable);
        }
    }

    @Override
    public void completeSuccessCallback() {
        state.set(State.COMPLETED);
        releaseRequestOnce();
        if (completionHandler != null) {
            completionHandler.run();
        }
    }

    @Override
    public void writeStreamSuccessCallback() {
        if (writeCallbackHandler != null) {
            writeCallbackHandler.accept(null);
        }
    }

    @Override
    public void writeStreamErrorCallback(Throwable throwable) {
        // 流式路径的【异常终结点】：AbstractNettyStreamSender.onAllDataFailed() 只关连接、
        // 不挂 isComplete 监听器（正常结束那条走 onAllDataWritten → addRespEventListener(f,true)，
        // 已汇入 completeSuccessCallback），故这里必须让异步持有者退场，否则入站 buf 泄漏。
        // 单次守卫 + 流失败即终止 ⇒ 不会重复释放。
        releaseRequestOnce();
        if (writeCallbackHandler != null) {
            if (throwable == null) {
                throwable = DEFAULT_WRITE_ERROR_EXCEPTION;
            }
            writeCallbackHandler.accept(throwable);
        }
    }

    @Override
    public boolean isAsyncStarted() {
        return state.get() == State.ASYNC_STARTED;
    }

    @Override
    public boolean isAsyncComplete() {
        return state.get() == State.COMPLETED;
    }

    public boolean isAsyncDispatched() {
        return state.get() == State.DISPATCHED;
    }

    @Override
    public void addTimeoutHandler(Runnable handler) {
        this.timeoutHandler = handler;
    }

    @Override
    public void addErrorHandler(Consumer<Throwable> handler) {
        this.errorHandler = handler;
    }

    @Override
    public void addCompletionHandler(Runnable handler) {
        this.completionHandler = handler;
    }

    @Override
    public void start() {
        startAsync();
    }

    @Override
    public void start(long timeout) {
        setTimeout(timeout);
        startAsync();
    }

    @Override
    public boolean isStarted() {
        return state.get() != State.NEW;
    }

    public void addWriteCallbackHandler(Consumer<Throwable> handler) {
        this.writeCallbackHandler = handler;
    }

    public void setAsyncReadyCallback(Runnable callback) {
        this.asyncReadyCallback = callback;
    }

    public void executeAsyncReadyCallback() {
        if (asyncReadyCallback != null) {
            asyncReadyCallback.run();
            asyncReadyCallback = null;
        }
    }

    @Override
    public boolean isCompleted() {
        return state.get() == State.COMPLETED;
    }

    @Override
    public void complete() {
        completeSuccessCallback();
    }

    protected enum State {
        NEW, ASYNC_STARTED, DISPATCHED, COMPLETED
    }

    public static class DefaultWriteErrorException extends RuntimeException {
        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }
}
