package io.springperf.web.http.support;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;

/** 验证无请求体 GET 的轻量 FullHttpRequest 快路径及异常/body 回退语义。 */
class PerfHttpObjectAggregatorTest {

    private static DefaultHttpRequest bodylessRequest(String uri) {
        return new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri);
    }

    @Test
    void bodylessGet_emitsLightweightFullRequest_andSwallowsEmptyLast() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            DefaultHttpRequest head = bodylessRequest("/api/demo?x=1");
            head.headers().set("Host", "example.test");
            head.headers().set("X-Test", "v");
            channel.writeInbound(head);
            assertNull(channel.readInbound(), "等待 LastHttpContent 前不得提前输出");

            channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT);
            Object out = channel.readInbound();
            assertTrue(out instanceof FullHttpRequest);
            FullHttpRequest full = (FullHttpRequest) out;
            assertSame(head.headers(), full.headers(), "headers 应原样复用");
            assertEquals(HttpVersion.HTTP_1_1, full.protocolVersion());
            assertEquals(HttpMethod.GET, full.method());
            assertEquals("/api/demo?x=1", full.uri());
            assertEquals("example.test", full.headers().get("Host"));
            assertEquals("v", full.headers().get("X-Test"));
            assertEquals("0", full.headers().get(HttpHeaderNames.CONTENT_LENGTH),
                    "无 Content-Length 时应对齐 HttpObjectAggregator 补 0");
            assertFalse(full.content().isReadable());
            assertEquals(0, full.content().readableBytes());
            assertEquals(1, full.refCnt());
            assertSame(head.decoderResult(), full.decoderResult());

            full.retain();
            assertEquals(2, full.refCnt());
            assertFalse(full.release());
            assertTrue(full.release(), "内容应为可正常释放的引用计数空 buffer");
            assertNull(channel.readInbound(), "EMPTY_LAST 必须被吞掉，不得透传到下游");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_trailingHeaders_arePreserved() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            channel.writeInbound(bodylessRequest("/trail"));
            DefaultLastHttpContent last = new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER);
            last.trailingHeaders().set("X-Trailer", "t");
            channel.writeInbound(last);

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertEquals("t", full.trailingHeaders().get("X-Trailer"));
            assertTrue(full.release());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_pipelinedRequests_areOrderedAndIsolated() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            DefaultHttpRequest first = bodylessRequest("/first");
            first.headers().set("X-Id", "1");
            channel.writeInbound(first, LastHttpContent.EMPTY_LAST_CONTENT);
            DefaultHttpRequest second = bodylessRequest("/second");
            second.headers().set("X-Id", "2");
            channel.writeInbound(second, LastHttpContent.EMPTY_LAST_CONTENT);

            FullHttpRequest out1 = (FullHttpRequest) channel.readInbound();
            FullHttpRequest out2 = (FullHttpRequest) channel.readInbound();
            assertNotNull(out1);
            assertNotNull(out2);
            assertEquals("/first", out1.uri());
            assertEquals("1", out1.headers().get("X-Id"));
            assertEquals("0", out1.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertEquals("/second", out2.uri());
            assertEquals("2", out2.headers().get("X-Id"));
            assertEquals("0", out2.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertNotSame(out1.headers(), out2.headers());
            assertTrue(out1.release());
            assertTrue(out2.release());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_http10KeepAlive_preservesVersionAndHeaders() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            DefaultHttpRequest head = new DefaultHttpRequest(HttpVersion.HTTP_1_0, HttpMethod.GET, "/old");
            head.headers().set(HttpHeaderNames.CONNECTION, "keep-alive");
            channel.writeInbound(head, LastHttpContent.EMPTY_LAST_CONTENT);

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertEquals(HttpVersion.HTTP_1_0, full.protocolVersion());
            assertEquals("keep-alive", full.headers().get(HttpHeaderNames.CONNECTION));
            assertEquals("0", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertTrue(full.release());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_unexpectedContent_fallsBackToStandardAggregation() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            channel.writeInbound(bodylessRequest("/stream"));
            assertNull(channel.readInbound());
            channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("abc", StandardCharsets.UTF_8)));
            assertNull(channel.readInbound());
            channel.writeInbound(new DefaultLastHttpContent(Unpooled.copiedBuffer("def", StandardCharsets.UTF_8)));

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertEquals("abcdef", full.content().toString(StandardCharsets.UTF_8));
            assertEquals("6", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertTrue(full.release());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_nonEmptyLast_fallsBackToStandardAggregation() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            channel.writeInbound(bodylessRequest("/last-body"));
            channel.writeInbound(new DefaultLastHttpContent(Unpooled.copiedBuffer("body", StandardCharsets.UTF_8)));

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertEquals("body", full.content().toString(StandardCharsets.UTF_8));
            assertEquals("4", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertTrue(full.release());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_emptyNonLastContent_staysPendingUntilEmptyLast() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            channel.writeInbound(bodylessRequest("/empty-chunk"));
            channel.writeInbound(new DefaultHttpContent(Unpooled.EMPTY_BUFFER));
            assertNull(channel.readInbound());
            channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT);

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertFalse(full.content().isReadable());
            assertEquals("0", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertTrue(full.release());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_failedLast_fallsBackAndPropagatesDecoderFailure() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            channel.writeInbound(bodylessRequest("/bad-last"));
            DefaultLastHttpContent last = new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER);
            last.setDecoderResult(DecoderResult.failure(new IllegalStateException("bad last")));
            channel.writeInbound(last);

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertTrue(full.decoderResult().isFailure());
            assertTrue(full.release());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_withExpectHeader_usesStandardAggregationAndContinue() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            DefaultHttpRequest head = bodylessRequest("/expect");
            head.headers().set(HttpHeaderNames.EXPECT, "100-continue");
            channel.writeInbound(head);
            Object continueResponse = channel.readOutbound();
            assertNotNull(continueResponse, "Expect: 100-continue 不应被快路径绕过");
            assertTrue(continueResponse instanceof FullHttpResponse);
            assertEquals(HttpResponseStatus.CONTINUE, ((FullHttpResponse) continueResponse).status());
            ((FullHttpResponse) continueResponse).release();

            channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT);
            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertFalse(full.content().isReadable());
            assertEquals("0", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertTrue(full.release());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_withContentLengthZero_keepsStandardAggregationSemantics() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            DefaultHttpRequest head = bodylessRequest("/cl0");
            head.headers().set(HttpHeaderNames.CONTENT_LENGTH, "0");
            channel.writeInbound(head, LastHttpContent.EMPTY_LAST_CONTENT);

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertEquals("0", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertFalse(full.content().isReadable());
            assertTrue(full.release());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_incompleteConnection_cleansPendingStateOnChannelInactive() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            channel.writeInbound(bodylessRequest("/never-finished"));
            assertNull(channel.readInbound());
            channel.finishAndReleaseAll();
        } finally {
            if (channel.isOpen()) {
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test
    void supportMultipartAggregator_bodylessGet_usesFastPath() {
        EmbeddedChannel channel = new EmbeddedChannel(new SupportMultipartAggregator(1024 * 1024));
        try {
            DefaultHttpRequest head = bodylessRequest("/support-get");
            channel.writeInbound(head, LastHttpContent.EMPTY_LAST_CONTENT);

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertEquals("/support-get", full.uri());
            assertEquals("0", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertFalse(full.content().isReadable());
            assertTrue(full.release());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void rawHttpServerCodecPipeline_bodylessGetAndHttp10KeepAlive_bothSucceed() {
        EmbeddedChannel channel = new EmbeddedChannel(new io.netty.handler.codec.http.HttpServerCodec(),
                new PerfHttpObjectAggregator(1024));
        try {
            channel.writeInbound(Unpooled.copiedBuffer(
                    "GET /first?q=1 HTTP/1.1\r\nHost: example.test\r\n\r\n"
                            + "GET /legacy HTTP/1.0\r\nConnection: keep-alive\r\n\r\n",
                    StandardCharsets.UTF_8));

            FullHttpRequest first = (FullHttpRequest) channel.readInbound();
            FullHttpRequest second = (FullHttpRequest) channel.readInbound();
            assertNotNull(first);
            assertNotNull(second);
            assertEquals("/first?q=1", first.uri());
            assertEquals(HttpVersion.HTTP_1_1, first.protocolVersion());
            assertEquals("example.test", first.headers().get(HttpHeaderNames.HOST));
            assertEquals("0", first.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertFalse(first.content().isReadable());
            assertEquals("/legacy", second.uri());
            assertEquals(HttpVersion.HTTP_1_0, second.protocolVersion());
            assertEquals("keep-alive", second.headers().get(HttpHeaderNames.CONNECTION));
            assertEquals("0", second.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertFalse(second.content().isReadable());
            assertTrue(first.release());
            assertTrue(second.release());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void bodylessGet_nonMultipartPostWithoutBody_alsoUsesFastPath() {
        EmbeddedChannel channel = new EmbeddedChannel(new PerfHttpObjectAggregator(1024));
        try {
            DefaultHttpRequest head = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/empty-post");
            head.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/x-www-form-urlencoded");
            channel.writeInbound(head, LastHttpContent.EMPTY_LAST_CONTENT);

            FullHttpRequest full = (FullHttpRequest) channel.readInbound();
            assertNotNull(full);
            assertEquals(HttpMethod.POST, full.method());
            assertEquals("0", full.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            assertFalse(full.content().isReadable());
            assertTrue(full.release());
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
