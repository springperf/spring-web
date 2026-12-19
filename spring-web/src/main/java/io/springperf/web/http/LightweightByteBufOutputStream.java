package io.springperf.web.http;

import java.io.OutputStream;

import io.netty.buffer.ByteBuf;

/**
 * 通用的轻量 {@link ByteBuf} 输出流：实现标准 {@link OutputStream} 契约，仅持有目标
 * {@link ByteBuf} 引用，不维护起始下标、UTF 辅助流、关闭标记等额外字段。
 * <p>
 * 相比 Netty {@code ByteBufOutputStream}（32 B），本类对象约 16 B；适合只需要写字节、
 * 由调用方管理 buffer 生命周期的场景。语义与默认 {@code releaseOnClose=false} 的
 * {@code ByteBufOutputStream} 一致：{@link #close()} 不释放 buffer，{@link #flush()} 为 no-op。
 * </p>
 * <p>
 * 本类不提供 {@code DataOutput} 方法（如 writeInt/writeLong/writeUTF）或 {@code writtenBytes()} /
 * {@code buffer()} 等扩展方法；需要这些能力时请直接使用 {@code ByteBufOutputStream}。
 * </p>
 */
public final class LightweightByteBufOutputStream extends OutputStream {

    private final ByteBuf buffer;

    public LightweightByteBufOutputStream(ByteBuf buffer) {
        this.buffer = buffer;
    }

    @Override
    public void write(int b) {
        buffer.writeByte(b);
    }

    @Override
    public void write(byte[] b) {
        buffer.writeBytes(b);
    }

    @Override
    public void write(byte[] b, int off, int len) {
        buffer.writeBytes(b, off, len);
    }

    @Override
    public void flush() {
        // ByteBuf 写入即时生效，无内部编码缓冲
    }

    @Override
    public void close() {
        // 对齐 ByteBufOutputStream 默认 releaseOnClose=false：关闭不释放 buffer
    }
}
