package com.github.tvbox.osc.core.history;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight tagged UTF-8 codec for Room Cache BLOBs, eliminating Java ObjectOutputStream
 * overhead for Long/Integer/Boolean/String entries while transparently reading legacy
 * Java-serialized records (magic 0xAC 0xED) for full backward compatibility.
 */
public final class CacheValueCodec {
    private static final String PREFIX = "BX1:";

    private CacheValueCodec() {}

    public static byte[] encode(Object value) {
        if (value == null) return new byte[0];
        if (value instanceof Long) {
            return (PREFIX + "L:" + value).getBytes(StandardCharsets.UTF_8);
        }
        if (value instanceof Integer) {
            return (PREFIX + "I:" + value).getBytes(StandardCharsets.UTF_8);
        }
        if (value instanceof Boolean) {
            return (PREFIX + "B:" + value).getBytes(StandardCharsets.UTF_8);
        }
        if (value instanceof String) {
            return (PREFIX + "S:" + value).getBytes(StandardCharsets.UTF_8);
        }
        return encodeLegacyJava(value);
    }

    public static Object decode(byte[] data) {
        if (data == null || data.length == 0) return null;
        if (hasTaggedPrefix(data)) {
            String text = new String(data, StandardCharsets.UTF_8);
            if (text.length() < 6 || text.charAt(5) != ':') return null;
            char type = text.charAt(4);
            String payload = text.substring(6);
            try {
                switch (type) {
                    case 'L': return Long.valueOf(Long.parseLong(payload));
                    case 'I': return Integer.valueOf(Integer.parseInt(payload));
                    case 'B': return Boolean.valueOf(Boolean.parseBoolean(payload));
                    case 'S': return payload;
                    default: return null;
                }
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (isLegacyJavaStream(data)) {
            return decodeLegacyJava(data);
        }
        return null;
    }

    public static boolean isTaggedFormat(byte[] data) {
        return hasTaggedPrefix(data);
    }

    private static boolean hasTaggedPrefix(byte[] data) {
        return data.length >= 6
                && data[0] == 'B' && data[1] == 'X' && data[2] == '1' && data[3] == ':';
    }

    private static boolean isLegacyJavaStream(byte[] data) {
        return data.length >= 2 && data[0] == (byte) 0xAC && data[1] == (byte) 0xED;
    }

    private static byte[] encodeLegacyJava(Object value) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(value);
            oos.flush();
            return baos.toByteArray();
        } catch (Exception ignored) {
            return new byte[0];
        }
    }

    private static Object decodeLegacyJava(byte[] data) {
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(data))) {
            return ois.readObject();
        } catch (Exception ignored) {
            return null;
        }
    }
}
