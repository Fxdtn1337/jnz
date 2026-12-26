package dev.jnz;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 只读取 Android 二进制 XML 的字符串池和 manifest 属性，保留原始资源数据。 */
final class ApkManifest {
    String packageName = "";
    int minSdk = 1;
    int targetSdk = 1;
    String applicationName = "";

    static ApkManifest read(byte[] data) throws IOException {
        if (data == null || data.length < 8) throw new IOException("APK 缺少有效的 AndroidManifest.xml");
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if ((b.getShort(0) & 65535) != 3 || b.getInt(4) != data.length)
            throw new IOException("AndroidManifest.xml 必须是编译后的 Android 二进制 XML");
        ApkManifest result = new ApkManifest();
        List<String> strings = Collections.emptyList();
        try {
            for (int pos = b.getShort(2) & 65535; pos < data.length;) {
                int type = b.getShort(pos) & 65535, header = b.getShort(pos + 2) & 65535, size = b.getInt(pos + 4);
                if (header < 8 || size < header || size > data.length - pos) throw new IOException("Android XML 块越界");
                if (type == 1) {
                    if (header < 28) throw new IOException("Android 字符串池头损坏");
                    int count = b.getInt(pos + 8), flags = b.getInt(pos + 16), start = b.getInt(pos + 20);
                    if (count < 0 || count > (size - header) / 4 || start < header || start > size)
                        throw new IOException("Android 字符串池越界");
                    strings = new ArrayList<>();
                    for (int n = 0; n < count; n++) {
                        int offset = b.getInt(pos + header + n * 4);
                        if (offset < 0 || offset >= size - start) throw new IOException("Android 字符串偏移越界");
                        int[] at = {pos + start + offset};
                        int length = length(b, at, (flags & 256) != 0);
                        if ((flags & 256) != 0) length = length(b, at, true);
                        else length = Math.multiplyExact(length, 2);
                        if (length < 0 || at[0] > pos + size - length) throw new IOException("Android 字符串长度越界");
                        strings.add(new String(data, at[0], length, (flags & 256) != 0 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE));
                    }
                } else if (type == 0x102) {
                    if (header < 16 || size < header + 20) throw new IOException("Android XML 元素头损坏");
                    int ext = pos + header;
                    String tag = string(strings, b.getInt(ext + 4));
                    int start = b.getShort(ext + 8) & 65535, width = b.getShort(ext + 10) & 65535;
                    int count = b.getShort(ext + 12) & 65535;
                    if (width < 20 || start < 20 || start > size - header || count > (size - header - start) / width)
                        throw new IOException("Android XML 属性越界");
                    for (int n = 0; n < count; n++) {
                        int a = ext + start + n * width;
                        String name = string(strings, b.getInt(a + 4));
                        int valueType = b.get(a + 15) & 255, value = b.getInt(a + 16), raw = b.getInt(a + 8);
                        if (tag.equals("manifest") && name.equals("package"))
                            result.packageName = string(strings, valueType == 3 ? value : raw);
                        if (tag.equals("application") && name.equals("name"))
                            result.applicationName = string(strings, valueType == 3 ? value : raw);
                        if (tag.equals("uses-sdk") && (name.equals("minSdkVersion") || name.equals("targetSdkVersion"))) {
                            int api;
                            if (valueType == 16 || valueType == 17) api = value;
                            else {
                                try { api = Integer.parseInt(string(strings, valueType == 3 ? value : raw)); }
                                catch (NumberFormatException e) { throw new IOException("暂不支持预览 SDK 名称", e); }
                            }
                            if (api < 1 || api > 10000) throw new IOException("Android SDK 版本越界");
                            if (name.equals("minSdkVersion")) result.minSdk = api;
                            else result.targetSdk = api;
                        }
                    }
                }
                pos += size;
            }
        } catch (IndexOutOfBoundsException | ArithmeticException e) { throw new IOException("AndroidManifest.xml 损坏", e); }
        if (result.packageName.isEmpty()) throw new IOException("AndroidManifest.xml 缺少包名");
        result.targetSdk = Math.max(result.targetSdk, result.minSdk);
        if (result.applicationName.startsWith(".")) result.applicationName = result.packageName + result.applicationName;
        else if (!result.applicationName.isEmpty() && result.applicationName.indexOf('.') < 0)
            result.applicationName = result.packageName + "." + result.applicationName;
        return result;
    }

    private static int length(ByteBuffer b, int[] at, boolean utf8) {
        int a = utf8 ? b.get(at[0]++) & 255 : b.getShort(at[0]) & 65535;
        if (!utf8) at[0] += 2;
        int high = utf8 ? 128 : 32768;
        if ((a & high) == 0) return a;
        int next = utf8 ? b.get(at[0]++) & 255 : b.getShort(at[0]) & 65535;
        if (!utf8) at[0] += 2;
        return ((a & (high - 1)) << (utf8 ? 8 : 16)) | next;
    }

    private static String string(List<String> strings, int index) throws IOException {
        if (index < 0 || index >= strings.size()) throw new IOException("Android XML 字符串索引无效");
        return strings.get(index);
    }
}
