package io.github.bucket4j.distributed.serialization;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MapperTest {

    @Test
    void integerKeysUseFourBigEndianBytesAndSignedDecimalText() {
        assertArrayEquals(new byte[] {-1, -1, -1, -2}, Mapper.INT.toBytes(-2));
        assertEquals("-2", Mapper.INT.toString(-2));
    }

    @Test
    void longKeysPreserveBitsAboveTheIntegerRange() {
        long key = 0x0102030405060708L;
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, Mapper.LONG.toBytes(key));
        assertEquals(Long.toString(key), Mapper.LONG.toString(key));
    }

    @Test
    void stringKeysUseUtf8AndKeepTheirOriginalText() {
        String key = "a\u00e9";
        assertArrayEquals(new byte[] {'a', (byte) 0xc3, (byte) 0xa9}, Mapper.STRING.toBytes(key));
        assertEquals(key, Mapper.STRING.toString(key));
    }

    @Test
    void binaryKeysUsePaddedStandardBase64ForText() {
        byte[] key = {(byte) 0xfb, (byte) 0xff};
        assertArrayEquals(new byte[] {(byte) 0xfb, (byte) 0xff}, Mapper.BYTES.toBytes(key));
        assertEquals("+/8=", Mapper.BYTES.toString(key));
    }
}
