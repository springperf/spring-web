package io.springperf.web.core.async.stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.server.ServerHttpResponse;

import io.springperf.web.core.async.AsyncSupportRegistry;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

@ExtendWith(MockitoExtension.class)
class StreamEmitterTest {

    @Mock
    StreamSender streamSender;

    @Mock
    ServerHttpResponse serverHttpResponse;

    @Mock
    StreamSenderFactory streamSenderFactory;

    @Mock
    AsyncSupportRegistry asyncSupportRegistry;

    @Mock
    WebServerHttpRequest request;

    @Mock
    WebServerHttpResponse response;

    private StreamEmitter createEmitter() {
        return new StreamEmitter<Object>() {
            @Override
            public void encode(Object data, java.io.OutputStream out) {
                throw new UnsupportedOperationException();
            }

            @Override
            protected void extendResponse(ServerHttpResponse response) {
            }
        };
    }

    @Test
    void send_beforeInitialize_queuesData() throws Exception {
        StreamEmitter emitter = createEmitter();

        emitter.send("data1");
        emitter.send("data2");

        assertEquals(2, emitter.earlySendDataList.size());
    }

    @Test
    void send_afterInitialize_sendsDirectly() throws Exception {
        StreamEmitter emitter = createEmitter();
        emitter.initialize(streamSender);

        emitter.send("data");

        verify(streamSender).send("data");
    }

    @Test
    void initialize_sendsQueuedData() throws Exception {
        StreamEmitter emitter = createEmitter();
        emitter.send("queued1");
        emitter.send("queued2");

        List<Object> captured = snapshotSendAll();
        emitter.initialize(streamSender);

        // sendAll 收到的是 earlySendDataList 的同一引用，initialize 的 finally 会 clear，
        // 所以必须用快照断言调用瞬间的内容
        assertEquals(Arrays.asList("queued1", "queued2"), captured);
        assertTrue(emitter.earlySendDataList.isEmpty());
    }

    /**
     * 同步出错的 Publisher 会让 {@code onError → completeWithError} 在 {@code initialize} **之前**到达（订阅发生在 initialize 之前，见
     * {@code ReactiveReturnValueResolver}）。此时流已按错误终止，{@code initialize} 必须把错误 继续交给发送器，而不是用
     * {@code complete(false, null)} 把出错流当**正常**收尾 —— 后者会写出正常终止块， 违反本仓"错误终止不写正常 LastHttpContent"的不变式（见
     * {@code AbstractNettyStreamSender.onAllDataFailed}）。
     */
    @Test
    void completeWithError_beforeInitialize_forwardsErrorToSender() throws Exception {
        StreamEmitter emitter = createEmitter();
        IllegalStateException boom = new IllegalStateException("boom");

        emitter.completeWithError(boom);
        emitter.initialize(streamSender);

        verify(streamSender).complete(false, boom);
        verify(streamSender, never()).complete(false, null);
    }

    @Test
    void initialize_sendError_clearEarlyData() throws Exception {
        StreamEmitter emitter = createEmitter();
        emitter.send("data");
        doThrow(new IOException("send error")).when(streamSender).sendAll(any());

        try {
            emitter.initialize(streamSender);
        } catch (IOException ignored) {
        }

        assertTrue(emitter.earlySendDataList.isEmpty());
    }

    /**
     * 让 mock 的 sendAll 在调用瞬间把参数内容快照到返回的 List。 因为 sendAll 接收 earlySendDataList 同一引用，事后读取已被 clear。
     */
    private List<Object> snapshotSendAll() throws Exception {
        List<Object> captured = new ArrayList<>();
        doAnswer(invocation -> {
            List<?> batch = invocation.getArgument(0);
            captured.addAll(batch);
            return null;
        }).when(streamSender).sendAll(any());
        return captured;
    }

    @Test
    void complete_idempotent() {
        StreamEmitter emitter = createEmitter();

        emitter.complete();
        emitter.complete(); // second call should be no-op

        assertTrue(emitter.complete.get());
    }

    @Test
    void completeWithError_idempotent() {
        StreamEmitter emitter = createEmitter();

        emitter.completeWithError(new RuntimeException("error1"));
        emitter.completeWithError(new RuntimeException("error2")); // should be no-op

        assertTrue(emitter.complete.get());
    }

    @Test
    void complete_sendsToStreamSender() throws Exception {
        StreamEmitter emitter = createEmitter();
        emitter.initialize(streamSender);

        emitter.complete();

        // complete triggers deferredResult.setResult(null) first, then streamSender.complete
        verify(streamSender, timeout(100)).complete(false, null);
    }

    @Test
    void completeWithError_sendsToStreamSender() throws Exception {
        StreamEmitter emitter = createEmitter();
        emitter.initialize(streamSender);
        RuntimeException ex = new RuntimeException("fail");

        emitter.completeWithError(ex);

        // completeWithError triggers deferredResult.setErrorResult(ex) first, then streamSender.complete
        verify(streamSender, timeout(100)).complete(false, ex);
    }

    @Test
    void initializeWithError_clearsEarlyDataAndSetsError() throws Exception {
        StreamEmitter emitter = createEmitter();
        emitter.send("data");

        RuntimeException ex = new RuntimeException("init error");
        emitter.initializeWithError(ex);

        assertTrue(emitter.earlySendDataList.isEmpty());
        assertTrue(emitter.complete.get());
        assertTrue(emitter.deferredResult.hasResult());
        assertSame(ex, emitter.deferredResult.getResult());
    }

    @Test
    void initializeWithError_idempotent() {
        StreamEmitter emitter = createEmitter();

        emitter.initializeWithError(new RuntimeException("first"));
        emitter.initializeWithError(new RuntimeException("second"));

        assertTrue(emitter.complete.get());
    }

    @Test
    void onTimeout_calledWhenTimeoutFires() throws Exception {
        StreamEmitter emitter = createEmitter();
        Runnable timeoutHandler = mock(Runnable.class);

        emitter.onTimeout(timeoutHandler);

        // 反射获取 DeferredResult 的 timeoutCallback，模拟 DeferredResult 超时触发回调
        java.lang.reflect.Field field = org.springframework.web.context.request.async.DeferredResult.class
                .getDeclaredField("timeoutCallback");
        field.setAccessible(true);
        Runnable invoked = (Runnable) field.get(emitter.deferredResult);
        assertNotNull(invoked);
        invoked.run();

        verify(timeoutHandler).run();
    }

    @Test
    void getMaxFlushBytes_default_returns16k() {
        StreamEmitter emitter = createEmitter();

        assertEquals(16384, emitter.getMaxFlushBytes());
    }

    @Test
    void constructor_withTimeout() {
        StreamEmitter emitter = new StreamEmitter<Object>(5000L) {
            @Override
            public void encode(Object data, java.io.OutputStream out) {
                throw new UnsupportedOperationException();
            }

            @Override
            protected void extendResponse(ServerHttpResponse response) {
            }
        };

        assertNotNull(emitter.deferredResult);
    }

    @Test
    void constructor_noTimeout() {
        StreamEmitter emitter = new StreamEmitter<Object>((Long) null) {
            @Override
            public void encode(Object data, java.io.OutputStream out) {
                throw new UnsupportedOperationException();
            }

            @Override
            protected void extendResponse(ServerHttpResponse response) {
            }
        };

        assertNotNull(emitter.deferredResult);
    }

    @Test
    void constructor_nonPositiveTimeout_usesNoTimeout() {
        StreamEmitter emitter = new StreamEmitter<Object>(0L) {
            @Override
            public void encode(Object data, java.io.OutputStream out) {
                throw new UnsupportedOperationException();
            }

            @Override
            protected void extendResponse(ServerHttpResponse response) {
            }
        };

        assertNotNull(emitter.deferredResult);
    }

    @Test
    void complete_beforeInitialize_delaysDeferredResult() throws Exception {
        StreamEmitter emitter = createEmitter();
        emitter.send("early");

        emitter.complete(); // streamSender=null, should NOT trigger deferredResult or streamSender

        assertTrue(emitter.complete.get());
        assertFalse(emitter.deferredResult.hasResult());
        assertEquals(1, emitter.earlySendDataList.size());

        List<Object> captured = snapshotSendAll();
        emitter.initialize(streamSender);

        assertEquals(Arrays.asList("early"), captured);
        verify(streamSender, timeout(100)).complete(false, null);
    }

    /**
     * F2 并发 TOCTOU 的确定性用例：线程 A 已通过无锁 complete 检查、卡在 encode() 尚未进入 synchronized； 线程 B 此时 complete()。修复前 A 仍会把数据塞进
     * earlySendDataList，initialize() 在终止块之后补发。 用 earlyEncode 子类 + latch 钉住交错，不依赖随机调度（F1 的教训）。
     */
    @Test
    void send_concurrentComplete_betweenCheckAndQueue_throwsAndDoesNotQueue() throws Exception {
        CountDownLatch enteredEncode = new CountDownLatch(1);
        CountDownLatch releaseEncode = new CountDownLatch(1);
        StreamEmitter<Object> emitter = new StreamEmitter<Object>(true) {
            @Override
            public void encode(Object data, java.io.OutputStream out) throws IOException {
                enteredEncode.countDown();
                try {
                    if (!releaseEncode.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timeout waiting for release");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }

            @Override
            protected void extendResponse(ServerHttpResponse response) {
            }
        };

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Object> future = pool.submit(() -> {
                emitter.send("late");
                return null;
            });
            assertTrue(enteredEncode.await(5, TimeUnit.SECONDS), "线程 A 必须停在 encode 中");
            emitter.complete(); // B 置 complete=true；此时 streamSender 仍为 null
            releaseEncode.countDown();

            ExecutionException ex = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            assertTrue(ex.getCause() instanceof IllegalStateException,
                    "完成后的 send 必须抛 IllegalStateException，实际: " + ex.getCause());
            assertTrue(emitter.earlySendDataList.isEmpty(), "完成后的 send 不得入队");

            List<Object> captured = snapshotSendAll();
            emitter.initialize(streamSender);
            assertTrue(captured.isEmpty(), "initialize 不得补发已完成后的数据");
            verify(streamSender).complete(false, null);
        } finally {
            releaseEncode.countDown();
            pool.shutdownNow();
        }
    }

    /**
     * sender 已就绪时 send() 走无锁快路径直接返回，不进入 synchronized 块；此时另一线程 complete() 不应改变异常语义 —— 仍由 sender 自己的 completed
     * 校验（IOException）决定。该用例锁住快路径 不被后续重构误挪到带 emitter.complete 检查的慢路径里。
     */
    @Test
    void send_concurrentComplete_afterSenderReady_delegatesToSender() throws Exception {
        CountDownLatch enteredEncode = new CountDownLatch(1);
        CountDownLatch releaseEncode = new CountDownLatch(1);
        StreamEmitter<Object> emitter = new StreamEmitter<Object>(true) {
            @Override
            public void encode(Object data, java.io.OutputStream out) throws IOException {
                enteredEncode.countDown();
                try {
                    if (!releaseEncode.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timeout waiting for release");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }

            @Override
            protected void extendResponse(ServerHttpResponse response) {
            }
        };
        StreamSender readySender = mock(StreamSender.class);
        emitter.initialize(readySender);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Object> future = pool.submit(() -> {
                emitter.send("late");
                return null;
            });
            assertTrue(enteredEncode.await(5, TimeUnit.SECONDS), "线程 A 必须停在 encode 中");
            emitter.complete(); // emitter 已置位，但 sender 的 IOException 语义应保持不变
            releaseEncode.countDown();

            assertDoesNotThrow(() -> future.get(5, TimeUnit.SECONDS));
            // earlyEncode=true 时 sender 收到编码后的 byte[]；关键是证明 payload 交给了 sender
            verify(readySender).send(any(byte[].class));
        } finally {
            releaseEncode.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void encode_throwsUnsupportedOperation() {
        StreamEmitter emitter = createEmitter();

        assertThrows(UnsupportedOperationException.class,
                () -> emitter.encode("test", new java.io.ByteArrayOutputStream()));
    }
}
