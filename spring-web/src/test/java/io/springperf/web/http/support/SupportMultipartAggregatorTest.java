package io.springperf.web.http.support;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.http.*;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 {@link SupportMultipartAggregator} 对 multipart/form-data 请求的流式聚合。
 * <p>注意：Netty 4.1.137 {@code MessageAggregator.acceptInboundMessage} 会拒绝
 * {@code FullHttpMessage}（已聚合），故测试必须按真实管线（HttpServerCodec 解码产物）
 * 分块喂入 {@code HttpRequest} + {@code HttpContent} + {@code LastHttpContent}。</p>
 */
class SupportMultipartAggregatorTest {

    private static String multipartBody() {
        return "--boundary\r\n"
                + "Content-Disposition: form-data; name=\"field1\"\r\n\r\n"
                + "value1\r\n"
                + "--boundary\r\n"
                + "Content-Disposition: form-data; name=\"file1\"; filename=\"test.txt\"\r\n"
                + "Content-Type: text/plain\r\n\r\n"
                + "file-content\r\n"
                + "--boundary--\r\n";
    }

    private static DefaultHttpRequest multipartHead() {
        DefaultHttpRequest head = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/upload");
        head.headers().set("Content-Type", "multipart/form-data; boundary=boundary");
        head.headers().set("Transfer-Encoding", "chunked");
        return head;
    }

    @Test
    void nonMultipartRequest_chunked_usesDefaultAggregation() {
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024));
        DefaultHttpRequest head = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/api");
        head.headers().set("Content-Type", "application/x-www-form-urlencoded");
        head.headers().set("Transfer-Encoding", "chunked");

        channel.writeInbound(head);
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("a=1&b=2", StandardCharsets.UTF_8)));
        channel.writeInbound(new DefaultLastHttpContent());

        Object out = channel.readInbound();
        assertTrue(out instanceof FullHttpMessage);
        FullHttpMessage aggregated = (FullHttpMessage) out;
        assertEquals("a=1&b=2", aggregated.content().toString(StandardCharsets.UTF_8));
        aggregated.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartRequest_chunked_aggregatesToMultipartWebRequest() {
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024));
        channel.writeInbound(multipartHead());
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer(multipartBody(), StandardCharsets.UTF_8)));
        channel.writeInbound(new DefaultLastHttpContent());

        Object out = channel.readInbound();
        assertTrue(out instanceof NettyMultipartWebRequest, "multipart 请求应聚合为 NettyMultipartWebRequest，实际: "
                + (out == null ? "null" : out.getClass().getName()));
        NettyMultipartWebRequest multipart = (NettyMultipartWebRequest) out;
        assertTrue(multipart.getParameters().containsKey("field1"));
        assertTrue(multipart.getFiles().containsKey("file1"));
        multipart.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartRequest_contentSplitAcrossChunks_aggregates() {
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024));
        channel.writeInbound(multipartHead());

        String body = multipartBody();
        int mid = body.length() / 2;
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer(body.substring(0, mid), StandardCharsets.UTF_8)));
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer(body.substring(mid), StandardCharsets.UTF_8)));
        channel.writeInbound(new DefaultLastHttpContent());

        Object out = channel.readInbound();
        assertTrue(out instanceof NettyMultipartWebRequest);
        NettyMultipartWebRequest multipart = (NettyMultipartWebRequest) out;
        assertTrue(multipart.getParameters().containsKey("field1"));
        assertTrue(multipart.getFiles().containsKey("file1"));
        multipart.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartMode_acceptsHttpContentWhileActive() throws Exception {
        SupportMultipartResolver resolver = new SupportMultipartResolver();
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024 * 1024, resolver);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);

        channel.writeInbound(multipartHead());
        assertTrue(resolver.isMultipartMode(), "multipart 头到达后应进入 multipart 模式");
        assertTrue(aggregator.acceptInboundMessage(
                        new DefaultHttpContent(Unpooled.copiedBuffer("x", StandardCharsets.UTF_8))),
                "multipart 模式期间 HttpContent 应被接受");
        channel.finishAndReleaseAll();
    }

    @Test
    void handlerRemoved_releasesMultipartState() {
        SupportMultipartResolver resolver = new SupportMultipartResolver();
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024 * 1024, resolver);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);

        channel.writeInbound(multipartHead());
        assertTrue(resolver.isMultipartMode());

        channel.finishAndReleaseAll();
        assertFalse(resolver.isMultipartMode(), "pipeline 关闭后 multipart 状态应复位");
    }

    @Test
    void exceptionCaught_releasesMultipartState() {
        SupportMultipartResolver resolver = new SupportMultipartResolver();
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024 * 1024, resolver);
        // 追加吞异常的 tail handler，避免 EmbeddedChannel 将异常向上重抛
        EmbeddedChannel channel = new EmbeddedChannel(aggregator,
                new io.netty.channel.ChannelInboundHandlerAdapter() {
                    @Override
                    public void exceptionCaught(io.netty.channel.ChannelHandlerContext ctx, Throwable cause) {
                        // swallow
                    }
                });

        channel.writeInbound(multipartHead());
        assertTrue(resolver.isMultipartMode());
        channel.pipeline().fireExceptionCaught(new RuntimeException("test"));
        assertFalse(resolver.isMultipartMode(), "异常后 multipart 状态应复位");
        channel.finishAndReleaseAll();
    }

    /* ==================== 安全回归：multipart 大小限制 ==================== */

    @Test
    void multipartRequest_contentLengthHeaderExceedsLimit_rejectedWith413() {
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);

        DefaultHttpRequest head = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/upload");
        head.headers().set("Content-Type", "multipart/form-data; boundary=boundary");
        head.headers().set("Content-Length", "2048"); // 声明长度超过 1024 限制
        channel.writeInbound(head);

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse, "超限请求应返回 413，实际: "
                + (out == null ? "null" : out.getClass().getName()));
        assertEquals(HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, ((FullHttpResponse) out).status());
        FullHttpResponse rejected = (FullHttpResponse) out;
        assertEquals("close", rejected.headers().get(HttpHeaderNames.CONNECTION), "413 必须声明关闭连接");
        rejected.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartRequest_chunkedExceedsLimit_rejectedWith413() {
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(64);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);

        channel.writeInbound(multipartHead()); // chunked，无 Content-Length
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer(multipartBody(), StandardCharsets.UTF_8)));

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse, "chunked 超限请求应返回 413，实际: "
                + (out == null ? "null" : out.getClass().getName()));
        assertEquals(HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, ((FullHttpResponse) out).status());
        ((FullHttpResponse) out).release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartRequest_withinLimit_aggregatesNormally() {
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024 * 1024);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);
        channel.writeInbound(multipartHead());
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer(multipartBody(), StandardCharsets.UTF_8)));
        channel.writeInbound(new DefaultLastHttpContent());

        Object out = channel.readInbound();
        assertTrue(out instanceof NettyMultipartWebRequest, "未超限请求应正常聚合");
        ((NettyMultipartWebRequest) out).release();
        channel.finishAndReleaseAll();
    }

    /* ==================== 安全回归：multipart 解码失败转 400（2 号修复） ==================== */

    @Test
    void multipartRequest_decodeFailure_returns400() {
        // consume 解码失败抛出 DecoderException：应被聚合层捕获并转换为 HTTP 400 优雅关闭，
        // 而非裸异常经 exceptionCaught 直接关闭连接（fail-closed 但语义明确）。
        SupportMultipartResolver resolver = new SupportMultipartResolver() {
            @Override
            public void consume(HttpContent content) {
                throw new DecoderException("simulated decode failure");
            }
        };
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024 * 1024, resolver);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);

        channel.writeInbound(multipartHead());
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("garbage", StandardCharsets.UTF_8)));

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse, "解码失败的 multipart 应回写 400，实际: "
                + (out == null ? "null" : out.getClass().getName()));
        assertEquals(HttpResponseStatus.BAD_REQUEST, ((FullHttpResponse) out).status());
        ((FullHttpResponse) out).release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartRequest_partHeaderLimitWithRealResolver_doesNotDoubleRelease() {
        // 回归守护：真实 resolver 在 part header 超限时不得手动 release content —— 入参由解码管线统一释放，
        // 重复释放会让 MessageToMessageDecoder 的 finally 抛 IllegalReferenceCountException（400 本身已写出，
        // 但每个被拒请求都会在管线尾部多一条异常栈，E2E 只断言状态码，抓不到）。上面的 decodeFailure 用例
        // 用覆写 consume() 绕过了手动 release，无法覆盖此处，故必须用真实 resolver 走完整管线。
        SupportMultipartResolver resolver = new SupportMultipartResolver(1024 * 1024, -1, 5);
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024 * 1024, resolver);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);

        channel.writeInbound(multipartHead());
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer(multipartBody(), StandardCharsets.UTF_8)));

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse,
                "part header 超限应回写 400，实际: " + (out == null ? "null" : out.getClass().getName()));
        assertEquals(HttpResponseStatus.BAD_REQUEST, ((FullHttpResponse) out).status());
        ((FullHttpResponse) out).release();
        // 关键断言：管线中不得出现引用计数异常
        channel.checkException();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartRequest_decoderOfferFailureWithRealResolver_doesNotDoubleRelease() {
        // 回归守护（decoder.offer 失败路径）：part 缺 name 时 Netty 内部抛 NPE，resolver 包装成 DecoderException
        // 后 abort()。这里曾同样手动 release 入参，症状与 part header 超限一致：400 已写出，但 finally 再减
        // 一次 refCnt，管线尾部抛 IllegalReferenceCountException。覆写 consume() 的用例覆盖不到这条路径。
        SupportMultipartResolver resolver = new SupportMultipartResolver(1024 * 1024, -1, 8192);
        SupportMultipartAggregator aggregator = new SupportMultipartAggregator(1024 * 1024, resolver);
        EmbeddedChannel channel = new EmbeddedChannel(aggregator);

        channel.writeInbound(multipartHead());
        // 声明 boundary=boundary，但首个 part 没有 name 属性 → HttpPostMultipartRequestDecoder 内部 NPE
        channel.writeInbound(
                new DefaultLastHttpContent(Unpooled.copiedBuffer("--boundary\r\n\r\nv\r\n", StandardCharsets.UTF_8)));

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse,
                "畸形 part 应回写 400，实际: " + (out == null ? "null" : out.getClass().getName()));
        assertEquals(HttpResponseStatus.BAD_REQUEST, ((FullHttpResponse) out).status());
        ((FullHttpResponse) out).release();
        // 关键断言：解码失败路径同样不得留下引用计数异常
        channel.checkException();
        channel.finishAndReleaseAll();
    }

    /* ==================== 异常路径补充：请求头解码失败 / finish 失败 / 连接关闭 ==================== */

    @Test
    void malformedHead_decoderFailure_returns400AndCloses() {
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024));
        DefaultHttpRequest head = multipartHead();
        head.setDecoderResult(io.netty.handler.codec.DecoderResult
                .failure(new IllegalArgumentException("simulated bad header")));

        channel.writeInbound(head);

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse, "请求头解码失败应在聚合层直接回 400");
        FullHttpResponse resp = (FullHttpResponse) out;
        assertEquals(HttpResponseStatus.BAD_REQUEST, resp.status());
        assertEquals("close", resp.headers().get(HttpHeaderNames.CONNECTION), "坏请求应关闭连接");
        resp.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartFinish_tooLongFrame_returns413() {
        SupportMultipartResolver resolver = new SupportMultipartResolver() {
            @Override
            public NettyMultipartWebRequest finish() {
                throw new io.netty.handler.codec.TooLongFrameException("simulated file too large");
            }
        };
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024, resolver));

        channel.writeInbound(multipartHead());
        channel.writeInbound(new DefaultLastHttpContent());

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse, "finish 阶段文件超限应回 413");
        FullHttpResponse resp = (FullHttpResponse) out;
        assertEquals(HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, resp.status());
        assertEquals("close", resp.headers().get(HttpHeaderNames.CONNECTION), "413 必须声明关闭连接");
        resp.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void multipartFinish_decoderException_returns400() {
        SupportMultipartResolver resolver = new SupportMultipartResolver() {
            @Override
            public NettyMultipartWebRequest finish() {
                throw new DecoderException("simulated part count exceeded");
            }
        };
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024, resolver));

        channel.writeInbound(multipartHead());
        channel.writeInbound(new DefaultLastHttpContent());

        Object out = channel.readOutbound();
        assertTrue(out instanceof FullHttpResponse, "finish 阶段解码失败应回 400");
        assertEquals(HttpResponseStatus.BAD_REQUEST, ((FullHttpResponse) out).status());
        ((FullHttpResponse) out).release();
        channel.finishAndReleaseAll();
    }

    @Test
    void channelInactive_releasesMultipartState() {
        SupportMultipartResolver resolver = new SupportMultipartResolver();
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024, resolver));

        channel.writeInbound(multipartHead());
        assertTrue(resolver.isMultipartMode());

        channel.pipeline().fireChannelInactive();
        assertFalse(resolver.isMultipartMode(), "连接关闭后 multipart 状态应复位");

        channel.finishAndReleaseAll();
    }

    @Test
    void oversizedThenInFlightContent_allBuffersReleased() {
        // 回归：超限回 413 后，客户端在途的 HttpContent 若被父类 fire 到下游无人消费，
        // 池化 direct buffer 会泄漏（CI paranoid 报 20 处）。丢弃态必须让每个在途 content 归零。
        // 暂存出站 413 不完成 promise，以模拟真实 epoll 中响应写出与关闭前的在途消息窗口。
        int limit = 64;
        HoldWriteHandler hold = new HoldWriteHandler();
        EmbeddedChannel channel = new EmbeddedChannel(hold, new SupportMultipartAggregator(limit));
        channel.writeInbound(multipartHead());

        ByteBuf oversized = io.netty.buffer.PooledByteBufAllocator.DEFAULT.buffer(128);
        oversized.writeBytes(
                "--boundary\r\nContent-Disposition: form-data; name=\"x\"\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 20; i++) {
            oversized.writeByte('y');
        }
        channel.writeInbound(new DefaultHttpContent(oversized));
        assertEquals(0, oversized.refCnt(), "超限 content 应被释放");

        assertTrue(hold.held instanceof FullHttpResponse, "超限应回 413");
        FullHttpResponse rejected = (FullHttpResponse) hold.held;
        assertEquals(HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, rejected.status());
        assertEquals("close", rejected.headers().get(HttpHeaderNames.CONNECTION));

        for (int i = 0; i < 5; i++) {
            ByteBuf inFlight = io.netty.buffer.PooledByteBufAllocator.DEFAULT.buffer(32);
            inFlight.writeBytes(("chunk" + i).getBytes(StandardCharsets.UTF_8));
            channel.writeInbound(new DefaultHttpContent(inFlight));
            assertEquals(0, inFlight.refCnt(), "丢弃态下第 " + i + " 个在途 content 必须释放");
        }
        hold.releaseAndComplete();
        channel.finishAndReleaseAll();
    }

    @Test
    void oversizedThenChannelInactive_inFlightContentStillReleased() {
        // 回归 CI/Linux(epoll) 的 20 处泄漏：413 写出即 CLOSE，channelInactive 先于在途 content 到达。
        // releaseMultipart() 若在 inactive 时复位 discarding，这些 content 会被父类原样转发而泄漏。
        int limit = 64;
        HoldWriteHandler hold = new HoldWriteHandler();
        EmbeddedChannel channel = new EmbeddedChannel(hold, new SupportMultipartAggregator(limit));
        channel.writeInbound(multipartHead());

        ByteBuf oversized = io.netty.buffer.PooledByteBufAllocator.DEFAULT.buffer(128);
        oversized.writeBytes(
                "--boundary\r\nContent-Disposition: form-data; name=\"x\"\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 20; i++) {
            oversized.writeByte('y');
        }
        channel.writeInbound(new DefaultHttpContent(oversized));
        assertEquals(0, oversized.refCnt());

        // 关键差异：在途 content 之前先触发 inactive（Linux 上的真实顺序）
        channel.pipeline().fireChannelInactive();

        for (int i = 0; i < 5; i++) {
            ByteBuf inFlight = io.netty.buffer.PooledByteBufAllocator.DEFAULT.buffer(32);
            inFlight.writeBytes(("chunk" + i).getBytes(StandardCharsets.UTF_8));
            channel.pipeline().fireChannelRead(new DefaultHttpContent(inFlight));
            assertEquals(0, inFlight.refCnt(), "inactive 之后到达的在途 content 仍必须释放");
        }
        hold.releaseAndComplete();
        channel.finishAndReleaseAll();
    }

    @Test
    void discardState_nonHttpObjectPassedThroughWithoutCastFailure() {
        // 丢弃态只能接住 HttpObject：MessageToMessageDecoder 会把接受的入参强转为 HttpObject。
        // HTTP/2 stream 复位等非 HttpObject 帧在拒绝之后到达时，若也返回 true 会抛 ClassCastException。
        int limit = 64;
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(limit));
        channel.writeInbound(multipartHead());

        ByteBuf oversized = io.netty.buffer.PooledByteBufAllocator.DEFAULT.buffer(128);
        oversized.writeBytes(
                "--boundary\r\nContent-Disposition: form-data; name=\"x\"\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 20; i++) {
            oversized.writeByte('y');
        }
        channel.writeInbound(new DefaultHttpContent(oversized));
        Object rejected = channel.readOutbound();
        assertNotNull(rejected, "超限必须写出拒绝响应");
        assertEquals(HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, ((FullHttpResponse) rejected).status());
        ((FullHttpResponse) rejected).release();

        assertDoesNotThrow(() -> channel.pipeline().fireChannelRead("not-an-http-object"), "非 HttpObject 消息不应被强转而抛异常");
        channel.finishAndReleaseAll();
    }

    /** 暂存出站响应与 promise，模拟响应写出尚未触发 CLOSE 的在途窗口。 */
    private static final class HoldWriteHandler extends ChannelOutboundHandlerAdapter {
        private Object held;
        private ChannelPromise heldPromise;

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            held = msg;
            heldPromise = promise;
        }

        @Override
        public void flush(ChannelHandlerContext ctx) {
            // 暂存响应，等待测试触发释放
        }

        void releaseAndComplete() {
            if (held instanceof FullHttpResponse) {
                ((FullHttpResponse) held).release();
            }
            held = null;
            if (heldPromise != null) {
                heldPromise.trySuccess();
                heldPromise = null;
            }
        }
    }
}
