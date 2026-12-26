package dev.jnz;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

final class Archive {
    final Map<String, byte[]> entries = new LinkedHashMap<>();
    final Set<String> storedLibraries = new LinkedHashSet<>();
    final Set<String> storedEntries = new LinkedHashSet<>();
    private final Map<String, String> comments = new HashMap<>();
    private Archive() {}

    static Archive read(Path path, boolean inspectOnly, InspectionProgress progress) throws IOException {
        Archive archive = new Archive();
        byte[] buffer = new byte[16384];
        byte[] empty = new byte[0];
        try (ZipFile zip = new ZipFile(path.toFile())) {
            Enumeration<? extends ZipEntry> all = zip.entries();
            while (all.hasMoreElements()) {
                progress.update("读取 JAR", archive.entries.size(), zip.size());
                ZipEntry entry = all.nextElement();
                String name = entry.getName();
                if (archive.entries.containsKey(name)) throw new IOException("输入包含重复条目 " + name);
                // The inspection pipeline needs resource names for collision checks, but never their bytes.
                if (inspectOnly && !name.endsWith(".class") && !"META-INF/MANIFEST.MF".equalsIgnoreCase(name)) {
                    archive.entries.put(name, empty);
                    continue;
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = zip.getInputStream(entry)) {
                    int n;
                    while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
                }
                if (!inspectOnly && entry.getComment() != null) archive.comments.put(name, entry.getComment());
                if (!inspectOnly && entry.getMethod() == ZipEntry.STORED) archive.storedEntries.add(name);
                archive.entries.put(name, bytes.toByteArray());
            }
        }
        return archive;
    }

    static void checkWritable(Map<String, byte[]> entries) throws IOException {
        for (String name : entries.keySet()) {
            String upper = name.toUpperCase(Locale.ROOT);
            if (upper.matches("META-INF/(SIG-[^/]*|[^/]+[.](SF|RSA|DSA|EC))"))
                throw new IOException("输入 JAR 包含签名，请使用签名前的构建产物 " + name);
            String base = name.replaceFirst("^(?:BOOT-INF/classes/)?(?:META-INF/versions/[0-9]+/)?", "");
            if (base.startsWith("dev/jnz/runtime/") || base.startsWith("META-INF/jnz/"))
                throw new IOException("输入已使用 jnative-zig 运行时命名空间 " + name);
        }
    }

    interface Writer { void write(OutputStream out) throws IOException; }

    static void publish(Path dest, Writer writer) throws IOException {
        Path directory = dest.toAbsolutePath().normalize().getParent();
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, ".jnative-", ".tmp");
        try {
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(temp))) { writer.write(out); }
            try { Files.move(temp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ignored) { Files.move(temp, dest, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    void writeJar(Path dest) throws IOException {
        publish(dest, stream -> {
            try (ZipOutputStream zip = new ZipOutputStream(stream)) {
                // 将 manifest 置于首位，兼容 JarInputStream 的顺序读取方式。
                List<String> names = new ArrayList<String>(entries.keySet());
                if (names.remove("META-INF/MANIFEST.MF")) names.add(0, "META-INF/MANIFEST.MF");
                for (String name : names) {
                    ZipEntry entry = new ZipEntry(name);
                    entry.setTime(315532800000L);
                    // Boot 按偏移直接读取嵌套依赖，并用条目注释标记 requiresUnpack。
                    entry.setComment(comments.get(name));
                    byte[] data = entries.get(name);
                    if (storedLibraries.contains(name) || storedEntries.contains(name) || (name.startsWith("BOOT-INF/lib/") && !entry.isDirectory())) {
                        CRC32 crc = new CRC32();
                        crc.update(data);
                        entry.setMethod(ZipEntry.STORED);
                        entry.setSize(data.length);
                        entry.setCrc(crc.getValue());
                    }
                    zip.putNextEntry(entry);
                    zip.write(data);
                    zip.closeEntry();
                }
            }
        });
    }

    /** APK 中的资源表按 4 字节对齐，原样存放的 SO 按 16 KB 对齐。 */
    void writeApk(Path dest) throws IOException {
        publish(dest, stream -> {
            CountingOutput counter = new CountingOutput(stream);
            try (ZipOutputStream zip = new ZipOutputStream(counter)) {
                for (Map.Entry<String, byte[]> item : entries.entrySet()) {
                    String name = item.getKey();
                    byte[] data = item.getValue();
                    ZipEntry entry = new ZipEntry(name);
                    entry.setTime(315532800000L);
                    if (storedLibraries.contains(name) || storedEntries.contains(name) || name.equals("resources.arsc")) {
                        CRC32 crc = new CRC32(); crc.update(data);
                        entry.setMethod(ZipEntry.STORED); entry.setSize(data.length); entry.setCrc(crc.getValue());
                        int alignment = name.endsWith(".so") ? 16384 : 4;
                        int pad = (int) ((alignment - (counter.count + 30 + name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length) % alignment) % alignment);
                        if (pad > 0) {
                            if (pad < 4) pad += alignment;
                            byte[] extra = new byte[pad];
                            extra[0] = 0x35; extra[1] = (byte) 0xd9;
                            extra[2] = (byte) (pad - 4); extra[3] = (byte) ((pad - 4) >>> 8);
                            entry.setExtra(extra);
                        }
                    }
                    zip.putNextEntry(entry); zip.write(data); zip.closeEntry();
                }
            }
        });
    }

    private static final class CountingOutput extends FilterOutputStream {
        long count;
        CountingOutput(OutputStream out) { super(out); }
        @Override public void write(int b) throws IOException { out.write(b); count++; }
        @Override public void write(byte[] b, int offset, int length) throws IOException { out.write(b, offset, length); count += length; }
    }
}
