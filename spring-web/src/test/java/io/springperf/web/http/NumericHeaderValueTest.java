package io.springperf.web.http;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NumericHeaderValueTest {

    @Test
    void digitsMatchLongToStringForBoundaryValues() {
        long[] values = {0L, 1L, 9L, 10L, 99L, 100L, 12345L, 999_999_999L,
                Long.MAX_VALUE / 10, Long.MAX_VALUE};
        for (long v : values) {
            String expected = Long.toString(v);
            NumericHeaderValue value = new NumericHeaderValue(v);
            assertEquals(expected.length(), value.length(), "length for " + v);
            assertEquals(expected, value.toString(), "toString for " + v);
            for (int i = 0; i < expected.length(); i++) {
                assertEquals(expected.charAt(i), value.charAt(i), "charAt(" + i + ") for " + v);
            }
            assertEquals(expected.hashCode(), value.hashCode(), "hashCode for " + v);
            assertEquals(v == 0L, value.equals("0"));
            assertEquals(value, expected, "equals String for " + v);
        }
    }

    @Test
    void subSequenceAndInvalidBounds() {
        NumericHeaderValue value = new NumericHeaderValue(123456);
        assertEquals("2345", value.subSequence(1, 5).toString());
        assertEquals("", value.subSequence(2, 2).toString());
        assertThrows(IndexOutOfBoundsException.class, () -> value.charAt(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> value.charAt(value.length()));
        assertThrows(IndexOutOfBoundsException.class, () -> value.subSequence(0, 7));
        assertThrows(IllegalArgumentException.class, () -> new NumericHeaderValue(-1));
    }
}
