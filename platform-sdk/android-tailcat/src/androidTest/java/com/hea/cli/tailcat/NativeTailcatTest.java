package com.hea.cli.tailcat;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Actual Android/JNI/official Go image tests; no supplier connection or user data. */
@RunWith(AndroidJUnit4.class)
public class NativeTailcatTest {
    @Test public void realAbiTokenCancellationAndRetiredHandles() throws Exception {
        assertEquals(1, NativeTailcat.abiVersion());
        var executor = Executors.newSingleThreadExecutor();
        long previous = 0;
        try {
            for (int i = 0; i < 32; i++) {
                long[] token = NativeTailcat.token(1_000_000_000L);
                assertEquals(0, token[0]); assertNotEquals(0, token[1]); assertNotEquals(previous, token[1]);
                try {
                    assertEquals(0, (int)executor.submit(() -> NativeTailcat.cancel(token[1])).get(5, TimeUnit.SECONDS));
                } finally { assertEquals(0, NativeTailcat.close(token[1])); }
                assertEquals(2, NativeTailcat.close(token[1]));
                assertEquals(2, NativeTailcat.cancel(token[1]));
                previous = token[1];
            }
            assertArrayEquals(new long[]{1, 0}, NativeTailcat.token(-2));
        } finally { executor.shutdownNow(); }
    }

    @Test public void closedStreamsReturnCountsWithoutChangingCallerBuffer() {
        byte[] data = new byte[]{7, 8, 9};
        long read = NativeTailcat.read(0, 0, data, 1, 1);
        assertEquals(2, read >>> 32); assertEquals(0, read & 0xffffffffL);
        assertArrayEquals(new byte[]{7, 8, 9}, data);
        long write = NativeTailcat.write(0, 0, data, 1, 1);
        assertEquals(2, write >>> 32); assertEquals(0, write & 0xffffffffL);
        assertEquals(2, NativeTailcat.closeWrite(0, 0));
        assertArrayEquals(new long[]{2, 0}, NativeTailcat.dial(0, 0, 80));
    }

    @Test public void invalidBuffersAndConfigurationFailBeforeNativeWork() {
        byte[] bytes = new byte[65537];
        assertThrows(IllegalArgumentException.class, () -> NativeTailcat.read(0, 0, bytes, 0, bytes.length));
        assertThrows(IllegalArgumentException.class, () -> NativeTailcat.read(0, 0, bytes, Integer.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> NativeTailcat.write(0, 0, bytes, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> NativeTailcat.write(0, 0, null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> NativeTailcat.dial(0, 0, 65536));
        assertThrows(IllegalArgumentException.class, () -> NativeTailcat.client(new byte[]{0}));
        assertThrows(IllegalArgumentException.class, () -> NativeTailcat.client(bytes));
        assertArrayEquals(new long[]{1, 0}, NativeTailcat.client("{\"address\":\"not-a-capability\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, NativeTailcat.abiVersion());
    }
}
