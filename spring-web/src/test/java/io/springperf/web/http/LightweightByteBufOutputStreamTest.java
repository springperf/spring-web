package io.springperf.web.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.OutputStream;

import org.junit.jupiter.api.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class LightweightByteBufOutputStreamTest {

    @Test
    void writesByteArrayAndIntDirectlyToBuffer() throws Exception {
        ByteBuf buf = Unpooled.buffer();
        try {
            OutputStream out = new LightweightByteBufOutputStream(buf);
            out.write(new byte[] {1, 2, 3});
            out.write(4);
            out.write(new byte[] {5, 6, 7}, 1, 2);
            out.flush();
            out.close();

            byte[] expected = {1, 2, 3, 4, 6, 7};
            byte[] actual = new byte[buf.readableBytes()];
            buf.readBytes(actual);
            assertEquals(expected.length, actual.length);
            for (int i = 0; i < expected.length; i++) {
                assertEquals(expected[i], actual[i]);
            }
            // close 不释放 buffer，调用方仍持有并可管理生命周期
            assertEquals(1, buf.refCnt());
        } finally {
            buf.release();
        }
    }

    @Test
    void writeAfterCloseStillMatchesByteBufOutputStreamDefaultSemantics() throws Exception {
        ByteBuf buf = Unpooled.buffer();
        try {
            OutputStream out = new LightweightByteBufOutputStream(buf);
            out.close();
            out.write(new byte[] {9});
            assertEquals(1, buf.readableBytes());
            assertEquals(9, buf.readByte());
        } finally {
            buf.release();
        }
    }

    @Test
    void invalidRangePropagatesBufferException() {
        ByteBuf buf = Unpooled.buffer();
        try {
            OutputStream out = new LightweightByteBufOutputStream(buf);
            assertThrows(IndexOutOfBoundsException.class,
                    () -> out.write(new byte[2], 2, 1));
        } finally {
            buf.release();
        }
    }
}
