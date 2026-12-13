package io.springperf.web.http.support;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.AbstractReferenceCounted;

/**
 * 无请求体 GET/HEAD 的轻量 {@link FullHttpRequest} 视图。
 * <p>
 * 直接委托原始 {@link HttpRequest} 的请求行 / headers / decoderResult，空内容复用不可变的
 * {@link Unpooled#EMPTY_BUFFER}，引用计数由本对象自身维护，避免为每个无体请求额外分配
 * {@link DefaultFullHttpRequest} 与可计数的空内容 buffer。
 * </p>
 * <p>
 * copy/duplicate/replace 仍按 Netty 原语义返回独立的 {@link DefaultFullHttpRequest}，保证冷路径兼容。
 * </p>
 */
final class BodylessFullHttpRequest extends AbstractReferenceCounted implements FullHttpRequest {

    private final HttpRequest delegate;
    private final HttpHeaders trailingHeaders;

    BodylessFullHttpRequest(HttpRequest delegate, HttpHeaders trailingHeaders) {
        this.delegate = delegate;
        this.trailingHeaders = trailingHeaders;
    }

    @Override
    public HttpVersion protocolVersion() {
        return delegate.protocolVersion();
    }

    @Override
    public HttpVersion getProtocolVersion() {
        return delegate.getProtocolVersion();
    }

    @Override
    public FullHttpRequest setProtocolVersion(HttpVersion version) {
        delegate.setProtocolVersion(version);
        return this;
    }

    @Override
    public HttpMethod method() {
        return delegate.method();
    }

    @Override
    public HttpMethod getMethod() {
        return delegate.getMethod();
    }

    @Override
    public FullHttpRequest setMethod(HttpMethod method) {
        delegate.setMethod(method);
        return this;
    }

    @Override
    public String uri() {
        return delegate.uri();
    }

    @Override
    public String getUri() {
        return delegate.getUri();
    }

    @Override
    public FullHttpRequest setUri(String uri) {
        delegate.setUri(uri);
        return this;
    }

    @Override
    public HttpHeaders headers() {
        return delegate.headers();
    }

    @Override
    public DecoderResult decoderResult() {
        return delegate.decoderResult();
    }

    @Override
    public DecoderResult getDecoderResult() {
        return delegate.decoderResult();
    }

    @Override
    public void setDecoderResult(DecoderResult result) {
        delegate.setDecoderResult(result);
    }

    @Override
    public HttpHeaders trailingHeaders() {
        return trailingHeaders;
    }

    @Override
    public ByteBuf content() {
        return Unpooled.EMPTY_BUFFER;
    }

    @Override
    public FullHttpRequest copy() {
        return copyView();
    }

    @Override
    public FullHttpRequest duplicate() {
        return copyView();
    }

    @Override
    public FullHttpRequest retainedDuplicate() {
        return copyView();
    }

    private FullHttpRequest copyView() {
        DefaultHttpRequest requestCopy = new DefaultHttpRequest(protocolVersion(), method(), uri(), headers().copy());
        requestCopy.setDecoderResult(decoderResult());
        return new BodylessFullHttpRequest(requestCopy, trailingHeaders().copy());
    }

    @Override
    public FullHttpRequest replace(ByteBuf content) {
        DefaultFullHttpRequest copy = new DefaultFullHttpRequest(protocolVersion(), method(), uri(), content,
                headers().copy(), trailingHeaders().copy());
        copy.setDecoderResult(decoderResult());
        return copy;
    }

    @Override
    public FullHttpRequest retain() {
        super.retain();
        return this;
    }

    @Override
    public FullHttpRequest retain(int increment) {
        super.retain(increment);
        return this;
    }

    @Override
    public FullHttpRequest touch() {
        return this;
    }

    @Override
    public FullHttpRequest touch(Object hint) {
        return this;
    }

    @Override
    protected void deallocate() {
        // 共享不可变空内容，委托的 HttpRequest/headers 无引用计数资源需要释放。
    }

    @Override
    public int hashCode() {
        return delegate.hashCode();
    }

    @Override
    public boolean equals(Object obj) {
        if (obj == this) {
            return true;
        }
        if (!(obj instanceof BodylessFullHttpRequest)) {
            return false;
        }
        BodylessFullHttpRequest other = (BodylessFullHttpRequest) obj;
        return delegate.equals(other.delegate) && trailingHeaders.equals(other.trailingHeaders);
    }

    @Override
    public String toString() {
        return delegate.toString();
    }
}
