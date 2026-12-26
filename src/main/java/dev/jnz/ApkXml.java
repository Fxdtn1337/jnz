package dev.jnz;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 重建二进制 Manifest 的字符串池并更新 Application 名称，保留其他 XML 块。 */
final class ApkXml {
    private ApkXml() {}
    static byte[] application(byte[] data, String className) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        List<byte[]> blocks = new ArrayList<>();
        List<String> strings = new ArrayList<>();
        int poolIndex = -1, mapIndex = -1, appIndex = -1;
        for (int p = 8; p < data.length;) {
            int size = b.getInt(p + 4), type = b.getShort(p) & 65535;
            if (size < 8 || size > data.length - p) throw new IOException("Manifest 块越界");
            byte[] block = Arrays.copyOfRange(data, p, p + size);
            if (type == 1) {
                poolIndex = blocks.size();
                int flags = b.getInt(p + 16), count = b.getInt(p + 8), start = b.getInt(p + 20);
                if (b.getInt(p + 12) != 0) throw new IOException("Manifest 字符串池包含暂不支持的样式");
                for (int i = 0; i < count; i++) {
                    int at = p + start + b.getInt(p + (b.getShort(p + 2) & 65535) + i * 4);
                    int[] cursor = {at};
                    int length = len(b, cursor, (flags & 256) != 0);
                    if ((flags & 256) != 0) length = len(b, cursor, true);
                    else length *= 2;
                    strings.add(new String(data, cursor[0], length, (flags & 256) != 0 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE));
                }
            } else if (type == 0x180) mapIndex = blocks.size();
            else if (type == 0x102 && strings.get(b.getInt(p + (b.getShort(p + 2) & 65535) + 4)).equals("application"))
                appIndex = blocks.size();
            blocks.add(block); p += size;
        }
        if (poolIndex < 0 || appIndex < 0) throw new IOException("Manifest 缺少 application 或字符串池");
        int ns = strings.indexOf("http://schemas.android.com/apk/res/android");
        if (ns < 0) throw new IOException("Manifest 缺少 Android 命名空间");
        int name = strings.indexOf("name");
        if (name < 0) { name = strings.size(); strings.add("name"); }
        int value = strings.size(); strings.add(className);
        ByteArrayOutputStream poolData = new ByteArrayOutputStream();
        int[] offsets = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            offsets[i] = poolData.size();
            String text = strings.get(i);
            writeLength(poolData, text.length());
            poolData.write(text.getBytes(StandardCharsets.UTF_16LE)); poolData.write(0); poolData.write(0);
        }
        while ((poolData.size() & 3) != 0) poolData.write(0);
        ByteBuffer pool = ByteBuffer.allocate(28 + offsets.length * 4 + poolData.size()).order(ByteOrder.LITTLE_ENDIAN);
        pool.putShort((short) 1).putShort((short) 28).putInt(pool.capacity()).putInt(offsets.length).putInt(0).putInt(0)
                .putInt(28 + offsets.length * 4).putInt(0);
        for (int offset : offsets) pool.putInt(offset);
        pool.put(poolData.toByteArray()); blocks.set(poolIndex, pool.array());
        byte[] oldMap = mapIndex < 0 ? new byte[8] : blocks.get(mapIndex);
        int mapSize = Math.max(oldMap.length, 8 + (name + 1) * 4);
        ByteBuffer map = ByteBuffer.wrap(Arrays.copyOf(oldMap, mapSize)).order(ByteOrder.LITTLE_ENDIAN);
        map.putShort(0, (short) 0x180).putShort(2, (short) 8).putInt(4, mapSize).putInt(8 + name * 4, 0x01010003);
        if (mapIndex < 0) {
            blocks.add(poolIndex + 1, map.array());
            if (appIndex > poolIndex) appIndex++;
        } else blocks.set(mapIndex, map.array());
        byte[] app = blocks.get(appIndex);
        ByteBuffer a = ByteBuffer.wrap(app).order(ByteOrder.LITTLE_ENDIAN);
        int header = a.getShort(2) & 65535, start = a.getShort(header + 8) & 65535;
        int width = a.getShort(header + 10) & 65535, count = a.getShort(header + 12) & 65535;
        int at = -1;
        for (int n = 0; n < count; n++) {
            int pos = header + start + n * width;
            if (a.getInt(pos) == ns && a.getInt(pos + 4) == name) { at = pos; break; }
        }
        if (at < 0) {
            int end = header + start + count * width;
            byte[] larger = new byte[app.length + width];
            System.arraycopy(app, 0, larger, 0, end);
            System.arraycopy(app, end, larger, end + width, app.length - end);
            app = larger; a = ByteBuffer.wrap(app).order(ByteOrder.LITTLE_ENDIAN);
            a.putInt(4, app.length).putShort(header + 12, (short) (count + 1)); at = end;
        }
        a.putInt(at, ns).putInt(at + 4, name).putInt(at + 8, value).putShort(at + 12, (short) 8)
                .put(at + 14, (byte) 0).put(at + 15, (byte) 3).putInt(at + 16, value);
        blocks.set(appIndex, app);
        int size = 8; for (byte[] block : blocks) size += block.length;
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        out.putShort((short) 3).putShort((short) 8).putInt(size);
        for (byte[] block : blocks) out.put(block);
        return out.array();
    }

    private static int len(ByteBuffer b, int[] cursor, boolean utf8) {
        int x = utf8 ? b.get(cursor[0]++) & 255 : b.getShort(cursor[0]) & 65535;
        if (!utf8) cursor[0] += 2;
        int high = utf8 ? 128 : 32768;
        if ((x & high) == 0) return x;
        int y = utf8 ? b.get(cursor[0]++) & 255 : b.getShort(cursor[0]) & 65535;
        if (!utf8) cursor[0] += 2;
        return ((x & (high - 1)) << (utf8 ? 8 : 16)) | y;
    }
    private static void writeLength(OutputStream out, int length) throws IOException {
        if (length >= 32768) { out.write((length >>> 16) & 255); out.write((length >>> 24) | 128); }
        out.write(length & 255); out.write((length >>> 8) & 255);
    }
}
