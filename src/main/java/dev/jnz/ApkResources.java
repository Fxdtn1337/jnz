package dev.jnz;

import java.io.IOException;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;

/** 对资源表全局字符串池中的文件路径做等长替换，保留资源 ID 和逻辑资源名。 */
final class ApkResources {
    private ApkResources() {}
    static Map<String, String> rename(Map<String, byte[]> entries, Set<String> stored) throws IOException {
        byte[] source = entries.get("resources.arsc");
        Map<String, String> changed = new LinkedHashMap<>();
        if (source == null) return changed;
        byte[] data = source.clone();
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (data.length < 12 || b.getShort(0) != 2 || b.getInt(4) != data.length) throw new IOException("resources.arsc 头损坏");
        SecureRandom random = new SecureRandom();
        for (int pos = b.getShort(2) & 65535; pos < data.length;) {
            int type = b.getShort(pos) & 65535, header = b.getShort(pos + 2) & 65535, size = b.getInt(pos + 4);
            if (header < 8 || size < header || size > data.length - pos) throw new IOException("资源表块越界");
            if (type == 1) {
                int count = b.getInt(pos + 8), flags = b.getInt(pos + 16), start = b.getInt(pos + 20);
                if (header < 28 || count < 0 || count > (size - header) / 4) throw new IOException("资源字符串池损坏");
                for (int n = 0; n < count; n++) {
                    int offset = b.getInt(pos + header + n * 4), at = pos + start + offset;
                    if (offset < 0 || at < pos + header || at >= pos + size) throw new IOException("资源字符串偏移越界");
                    boolean utf8 = (flags & 256) != 0;
                    int[] cursor = {at}; int chars = length(b, cursor, utf8), bytes = chars * 2;
                    if (utf8) bytes = length(b, cursor, true);
                    if (bytes < 0 || bytes > pos + size - cursor[0]) throw new IOException("资源路径长度越界");
                    String value = new String(data, cursor[0], bytes, utf8 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE);
                    if (!value.startsWith("res/") || !entries.containsKey(value) || value.endsWith("/")) continue;
                    String name = changed.get(value);
                    if (name == null) {
                        int slash = value.lastIndexOf('/'), dot = value.lastIndexOf('.');
                        if (value.endsWith(".9.png")) dot -= 2;
                        if (dot <= slash) dot = value.length();
                        int length = dot - slash - 1;
                        if (length < 2) continue;
                        for (int attempt = 0; attempt < 200; attempt++) {
                            StringBuilder out = new StringBuilder(value.substring(0, slash + 1));
                            for (int i = 0; i < length; i++) out.append((char) ('a' + random.nextInt(26)));
                            out.append(value.substring(dot));
                            if (!entries.containsKey(out.toString()) && !changed.containsValue(out.toString())) { name = out.toString(); break; }
                        }
                        if (name == null) throw new IOException("资源路径重命名空间不足 " + value);
                        changed.put(value, name);
                    }
                    byte[] replacement = name.getBytes(utf8 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE);
                    if (replacement.length != bytes || name.length() != chars) throw new IOException("资源路径不满足等长替换 " + value);
                    System.arraycopy(replacement, 0, data, cursor[0], bytes);
                }
                // 等长重命名不再保持字符串原有排序。
                b.putInt(pos + 16, flags & ~1);
            }
            pos += size;
        }
        for (Map.Entry<String, String> item : changed.entrySet()) {
            entries.put(item.getValue(), entries.remove(item.getKey()));
            if (stored.remove(item.getKey())) stored.add(item.getValue());
        }
        entries.put("resources.arsc", data);
        return changed;
    }
    private static int length(ByteBuffer b, int[] at, boolean utf8) {
        int x = utf8 ? b.get(at[0]++) & 255 : b.getShort(at[0]) & 65535;
        if (!utf8) at[0] += 2;
        int high = utf8 ? 128 : 32768;
        if ((x & high) == 0) return x;
        int y = utf8 ? b.get(at[0]++) & 255 : b.getShort(at[0]) & 65535;
        if (!utf8) at[0] += 2;
        return ((x & (high - 1)) << (utf8 ? 8 : 16)) | y;
    }
}
