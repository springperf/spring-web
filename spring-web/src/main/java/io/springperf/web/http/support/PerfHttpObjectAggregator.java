package io.springperf.web.http.support;

import java.util.List;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.UnpooledHeapByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpMessage;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.LastHttpContent;

/**
 * 针对“无请求体”请求的轻量 {@link HttpObjectAggregator}：跳过 {@code CompositeByteBuf}、{@code AggregatedFullHttpRequest}
 * 与 header 遍历，直接构造 {@link FullHttpRequest}（空但可引用计数的内容缓冲区 + 原 headers）。
 * <p>
 * 仅在请求头确定没有 body（无 {@code Content-Length}/{@code Transfer-Encoding}/{@code Expect}、解码成功）时进入待定态，等待随后的
 * 空 {@code LastHttpContent} 完成；若真实收到 body（如 HTTP/2 DATA 帧或非空 Last），立即回退到父类标准聚合，保持原有语义。
 * </p>
 */
public class PerfHttpObjectAggregator extends HttpObjectAggregator {

    /** 轻量、可正常 retain/release 的空内容缓冲区（Unpooled.EMPTY_BUFFER 的 release 恒为 false）。 */
    private static final class EmptyContentByteBuf extends UnpooledHeapByteBuf {

        private static final byte[] EMPTY_BYTES = new byte[0];

        private EmptyContentByteBuf(ByteBufAllocator alloc) {
            super(alloc, EMPTY_BYTES, 0);
        }
    }

    /** 尚未见到结束 content 的无 body 候选请求。 */
    private HttpRequest pendingBodylessRequest;

    public PerfHttpObjectAggregator(int maxContentLength) {
        super(maxContentLength);
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, HttpObject msg, List<Object> out) throws Exception {
        if (pendingBodylessRequest != null) {
            decodePending(ctx, msg, out);
            return;
        }
        if (msg instanceof HttpRequest && !(msg instanceof FullHttpMessage) && isBodylessCandidate((HttpRequest) msg)) {
            pendingBodylessRequest = (HttpRequest) msg;
            return;
        }
        super.decode(ctx, msg, out);
    }

    @Override
    public boolean acceptInboundMessage(Object msg) throws Exception {
        if (pendingBodylessRequest != null && msg instanceof HttpContent && !(msg instanceof FullHttpMessage)) {
            // pending 期间父类 aggregating 尚未置位，必须接住后续 content，避免 MessageToMessageDecoder 放行到下游
            return true;
        }
        return super.acceptInboundMessage(msg);
    }

    private void decodePending(ChannelHandlerContext ctx, HttpObject msg, List<Object> out) throws Exception {
        HttpRequest pending = pendingBodylessRequest;
        if (isBodylessEnd(msg)) {
            pendingBodylessRequest = null;
            LastHttpContent last = (LastHttpContent) msg;
            out.add(buildBodylessFullRequest(ctx.alloc(), pending, last.trailingHeaders()));
            return;
        }
        if (isEmptyNonLastContent(msg)) {
            // 空中间 content（如 HTTP/2 空 DATA）对标准聚合也无效果，保持待定态即可
            return;
        }
        pendingBodylessRequest = null;
        // 回退到父类：先补走 pending 起始聚合，再按正常 content 流程处理当前消息，保持异常/超限/DecoderResult 行为
        super.decode(ctx, pending, out);
        super.decode(ctx, msg, out);
    }

    private static boolean isBodylessCandidate(HttpRequest req) {
        if (!req.decoderResult().isSuccess()) {
            return false;
        }
        HttpHeaders headers = req.headers();
        return !headers.contains(HttpHeaderNames.CONTENT_LENGTH)
                && !headers.contains(HttpHeaderNames.TRANSFER_ENCODING)
                && !headers.contains(HttpHeaderNames.EXPECT);
    }

    private static boolean isBodylessEnd(HttpObject msg) {
        if (!(msg instanceof LastHttpContent)) {
            return false;
        }
        LastHttpContent last = (LastHttpContent) msg;
        return last.decoderResult().isSuccess() && !last.content().isReadable();
    }

    private static boolean isEmptyNonLastContent(HttpObject msg) {
        return msg instanceof HttpContent && !(msg instanceof LastHttpContent)
                && ((HttpContent) msg).decoderResult().isSuccess()
                && !((HttpContent) msg).content().isReadable();
    }

    private static FullHttpRequest buildBodylessFullRequest(ByteBufAllocator alloc, HttpRequest req,
            HttpHeaders trailingHeaders) {
        HttpHeaders headers = req.headers();
        // 对齐 HttpObjectAggregator.finishAggregation：缺 Content-Length 时补 0；字面量避免 Integer.toString 临时 String/[B
        if (!headers.contains(HttpHeaderNames.CONTENT_LENGTH)) {
            headers.set(HttpHeaderNames.CONTENT_LENGTH, "0");
        }
        ByteBuf content = new EmptyContentByteBuf(alloc);
        DefaultFullHttpRequest full = new DefaultFullHttpRequest(req.protocolVersion(), req.method(), req.uri(),
                content, headers, trailingHeaders, false);
        full.setDecoderResult(req.decoderResult());
        return full;
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        pendingBodylessRequest = null;
        super.handlerRemoved(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        pendingBodylessRequest = null;
        super.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        pendingBodylessRequest = null;
        super.exceptionCaught(ctx, cause);
    }
}
