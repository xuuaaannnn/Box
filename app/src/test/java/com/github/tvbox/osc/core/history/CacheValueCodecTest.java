package com.github.tvbox.osc.core.history;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CacheValueCodecTest {

    @Test
    public void encodesAndDecodesPrimitivesWithLightweightTaggedFormat() {
        byte[] longBytes = CacheValueCodec.encode(123456789L);
        assertTrue(CacheValueCodec.isTaggedFormat(longBytes));
        assertEquals(123456789L, CacheValueCodec.decode(longBytes));

        byte[] intBytes = CacheValueCodec.encode(42);
        assertTrue(CacheValueCodec.isTaggedFormat(intBytes));
        assertEquals(42, CacheValueCodec.decode(intBytes));

        byte[] boolBytes = CacheValueCodec.encode(Boolean.TRUE);
        assertTrue(CacheValueCodec.isTaggedFormat(boolBytes));
        assertEquals(Boolean.TRUE, CacheValueCodec.decode(boolBytes));

        byte[] strBytes = CacheValueCodec.encode("/storage/emulated/0/字幕:第1集.srt");
        assertTrue(CacheValueCodec.isTaggedFormat(strBytes));
        assertEquals("/storage/emulated/0/字幕:第1集.srt", CacheValueCodec.decode(strBytes));
    }

    @Test
    public void decodesLegacyJavaSerializedBlobsForBackwardCompatibility() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(Long.valueOf(987654L));
            oos.flush();
        }
        byte[] legacy = baos.toByteArray();
        assertFalse(CacheValueCodec.isTaggedFormat(legacy));
        assertEquals(987654L, CacheValueCodec.decode(legacy));

        assertNull(CacheValueCodec.decode(null));
        assertNull(CacheValueCodec.decode(new byte[0]));
        assertNull(CacheValueCodec.decode("corrupt".getBytes()));
    }
}
