package io.springperf.web.http;

/**
 * 非负 long 的十进制 {@link CharSequence} 视图，供 Netty header 值直接存储。
 * <p>
 * Netty {@code HttpHeaders.setInt/setLong} 会经 {@code Integer/Long.toString} 每响应分配一个 String 及内部 byte[]；
 * 而响应头编码器直接按 CharSequence 写出 ASCII 字节。本类只保留 long 与位数，零额外字符串分配；
 * {@link #toString()} 仅在调用方主动读取 header 字符串时生成。
 * </p>
 */
final class NumericHeaderValue implements CharSequence {

    private static final long[] POW10 = {
            1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L,
            100_000_000L, 1_000_000_000L, 10_000_000_000L, 100_000_000_000L,
            1_000_000_000_000L, 10_000_000_000_000L, 100_000_000_000_000L,
            1_000_000_000_000_000L, 10_000_000_000_000_000L,
            100_000_000_000_000_000L, 1_000_000_000_000_000_000L
    };

    private final long value;
    private final int length;

    NumericHeaderValue(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("value must be non-negative: " + value);
        }
        this.value = value;
        this.length = digitLength(value);
    }

    private static int digitLength(long value) {
        int n = 1;
        while (value >= 10) {
            value /= 10;
            n++;
        }
        return n;
    }

    @Override
    public int length() {
        return length;
    }

    @Override
    public char charAt(int index) {
        if (index < 0 || index >= length) {
            throw new IndexOutOfBoundsException(String.valueOf(index));
        }
        long divisor = POW10[length - 1 - index];
        return (char) ('0' + (value / divisor) % 10);
    }

    @Override
    public CharSequence subSequence(int start, int end) {
        if (start < 0 || end > length || start > end) {
            throw new IndexOutOfBoundsException(start + ".." + end);
        }
        return toString().subSequence(start, end);
    }

    @Override
    public String toString() {
        return Long.toString(value);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof CharSequence)) {
            return false;
        }
        CharSequence other = (CharSequence) obj;
        if (other.length() != length) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            if (charAt(i) != other.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = 0;
        for (int i = 0; i < length; i++) {
            h = 31 * h + charAt(i);
        }
        return h;
    }
}
