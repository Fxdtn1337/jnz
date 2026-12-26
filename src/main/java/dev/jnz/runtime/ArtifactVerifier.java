package dev.jnz.runtime;

import dev.jnz.JarLayout;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 仅供编译器 CLI 使用。先对照独立发布摘要，再读取交付目录，不执行目标代码。 */
public final class ArtifactVerifier {
    private static final Pattern CATALOG = Pattern.compile("META-INF/jnz/[0-9a-z]+-[0-9a-z]+/catalog\\.bin");
    // Java 8 没有 OutputStream.nullOutputStream()。按块丢弃已参与校验的内容。
    private static final OutputStream DISCARD = new OutputStream() {
        @Override public void write(int value) {}
        @Override public void write(byte[] bytes, int offset, int length) {}
    };
    private static final Pattern INDEX = Pattern.compile(
            "([a-z0-9_-]+)/(0|[1-9][0-9]*)/index\\.bin");

    private ArtifactVerifier() {}

    public static void verify(Path jar, String expected, Consumer<String> log) throws IOException {
        if (!expected.matches("[0-9a-fA-F]{64}"))
            throw new IllegalArgumentException("--sha256 需要可信发布记录中的 64 位十六进制 JAR 摘要");
        if (!MessageDigest.isEqual(DigestCodec.unhex(expected), DigestCodec.hash(jar)))
            throw new IOException("JAR SHA-256 校验失败 " + jar);
        Path libraries = jar.resolveSibling(jar.getFileName() + ".native");
        int external = 0, embedded = 0;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            String root = namespace(zip);
            Map<String, byte[]> catalog = CatalogReader.decode(
                    read(zip, root + ResourcePaths.catalog(), ResourceLimits.CATALOG_BYTES));
            for (Map.Entry<String, byte[]> entry : catalog.entrySet()) {
                String path = entry.getKey();
                byte[] bytes = read(zip, root + path, ResourceLimits.METADATA_BYTES);
                if (!MessageDigest.isEqual(DigestCodec.hash(bytes), entry.getValue()))
                    throw new IOException("模块元数据 SHA-256 校验失败 " + path);
                if (path.matches("(classes|groups)/[0-9]+")) continue;
                Matcher match = INDEX.matcher(path);
                if (!match.matches() || !PlatformTarget.SUPPORTED.contains(match.group(1)))
                    throw new IOException("不支持的模块目录条目 " + path);
                ModuleIndex index = ModuleIndex.decode(path, new DataInputStream(new ByteArrayInputStream(bytes)));
                String triple = match.group(1);
                int groupId = Integer.parseInt(match.group(2));
                if (index.format != ModuleFormat.EXTERNAL_MAGIC) {
                    ModuleSource source = new ModuleSource(triple, groupId, index) {
                        @Override InputStream openResource(String relative) throws IOException {
                            return open(zip, root + relative);
                        }
                    };
                    try {
                        ModuleTransfer.verifiedCopy(source, DISCARD);
                        if (root.startsWith("assets/") && PlatformTarget.ANDROID.contains(triple)) {
                            String nativePath = "lib/" + PlatformTarget.androidAbi(triple) + "/libjnz_"
                                    + DigestCodec.hex(index.digest).substring(0, 20) + ".so";
                            ModuleSource installed = new ModuleSource(triple, groupId, index) {
                                @Override InputStream openResource(String relative) throws IOException { return open(zip, nativePath); }
                            };
                            ModuleTransfer.verifiedCopy(installed, DISCARD);
                        }
                    } catch (IOException failure) {
                        throw new IOException("内置模块 " + source.label() + " 核验失败 " + failure.getMessage(), failure);
                    }
                    log.accept("内置模块校验通过 " + source.label() + (index.format == ModuleFormat.DIRECT_MAGIC
                            ? "，完整动态库" : "，分片 " + index.blocks + " 个"));
                    embedded++;
                    continue;
                }
                String name = ResourcePaths.external(triple, groupId, index.digest);
                index.verifyFile(libraries.resolve(name));
                log.accept("外置动态库校验通过 " + name);
                external++;
            }
        }
        if (external + embedded == 0) throw new IOException("模块目录缺少模块索引");
        log.accept("JAR SHA-256 和元数据校验通过，内置模块 " + embedded + " 个，外置库 " + external + " 个");
    }

    private static String namespace(ZipFile zip) throws IOException {
        Set<String> names = new HashSet<>();
        String root = null;
        for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
            String name = entries.nextElement().getName();
            String bootRoot = JarLayout.SPRING_BOOT.classRoot;
            String relative = name.startsWith(bootRoot) ? name.substring(bootRoot.length()) : name;
            if (relative.startsWith("assets/META-INF/jnz/")) relative = relative.substring("assets/".length());
            if (!relative.startsWith("META-INF/jnz/")) continue;
            if (!names.add(name)) throw new IOException("重复的模块资源 " + name);
            if (!CATALOG.matcher(relative).matches()) continue;
            if (root != null) throw new IOException("交付 JAR 中有多个模块目录");
            root = name.substring(0, name.lastIndexOf('/') + 1);
        }
        if (root == null) throw new IOException("未找到 J2Rust 模块目录");
        return root;
    }

    private static InputStream open(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) throw new IOException("缺少模块资源 " + name);
        return zip.getInputStream(entry);
    }

    private static byte[] read(ZipFile zip, String name, int limit) throws IOException {
        try (InputStream in = open(zip, name)) {
            return BinaryStream.limited(in, limit, name);
        }
    }
}
