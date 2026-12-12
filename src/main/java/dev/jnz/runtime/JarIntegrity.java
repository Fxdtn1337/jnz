package dev.jnz.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 在 Bootstrap.bind 的锁内执行。只有成功后才缓存，每个定义类加载器独立校验。 */
final class JarIntegrity {
    private static boolean verified;

    private JarIntegrity() {}

    static void verifyOnce() throws IOException {
        if (verified) return;
        String record = ManifestRoot.jarRecord();
        if (!record.isEmpty()) {
            String[] fields = record.split(":", -1);
            if (fields.length != 3) throw new IOException("JAR 完整性记录格式错误");
            try (ZipFile zip = new ZipFile(NativeLibrary.applicationJar().toFile())) {
                verify(zip, Integer.parseInt(fields[0]), Long.parseLong(fields[1]), DigestCodec.unhex(fields[2]));
            }
        }
        verified = true;
    }

    private static void verify(ZipFile zip, int count, long total, byte[] expected) throws IOException {
        if (zip.size() != count + 1) throw new IOException("JAR 完整性校验失败，条目数不匹配");
        Map<String, ZipEntry> entries = new TreeMap<>();
        for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
            ZipEntry entry = all.nextElement();
            if (entries.put(entry.getName(), entry) != null)
                throw new IOException("JAR 完整性校验失败，重复条目 " + entry.getName());
        }
        String root = ManifestRoot.classRoot() + ManifestRoot.class.getName().replace('.', '/') + ".class";
        if (entries.remove(root) == null) throw new IOException("JAR 完整性校验失败，缺少摘要类");
        MessageDigest digest = DigestCodec.sha256();
        byte[] buffer = new byte[65536];
        for (ZipEntry entry : entries.values()) {
            long remaining = entry.getSize();
            if (remaining < 0 || remaining > total) throw new IOException("JAR 完整性校验失败，条目长度越界");
            total -= remaining;
            DigestCodec.entryHeader(digest, entry.getName(), remaining);
            try (InputStream in = zip.getInputStream(entry)) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    remaining -= n;
                    if (remaining < 0) throw new IOException("JAR 完整性校验失败，条目解压长度越界");
                    digest.update(buffer, 0, n);
                }
                if (remaining != 0) throw new IOException("JAR 完整性校验失败，条目不完整");
            }
        }
        if (total != 0 || !MessageDigest.isEqual(digest.digest(), expected))
            throw new IOException("JAR 完整性校验失败，条目 SHA-256 或总长度不匹配");
    }
}
