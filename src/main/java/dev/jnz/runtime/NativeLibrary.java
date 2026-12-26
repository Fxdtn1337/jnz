package dev.jnz.runtime;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.Files;
import java.net.URISyntaxException;
import java.net.JarURLConnection;
import java.net.URL;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.io.InputStream;

/** 拼接并校验模块，再交给 JVM 和操作系统的标准动态库加载器。 */
final class NativeLibrary {
    private NativeLibrary() {}

    static void link(String target, int group) throws IOException {
        ModuleSource module;
        try {
            module = new ModuleSource(target, group);
        } catch (IOException error) {
            throw new IOException("无法读取本机模块 " + target + " / " + group + "，请检查构建目标和模块索引", error);
        }
        if (PlatformTarget.ANDROID.contains(target)) {
            String name = "jnz_" + DigestCodec.hex(module.index.digest).substring(0, 20);
            String path = "/lib/" + PlatformTarget.androidAbi(target) + "/lib" + name + ".so";
            try (InputStream in = NativeLibrary.class.getResourceAsStream(path)) {
                if (in != null) {
                    MessageDigest digest = DigestCodec.sha256();
                    long length = 0;
                    byte[] buffer = new byte[65536];
                    for (int count; (count = in.read(buffer)) != -1;) {
                        length += count;
                        if (length > module.index.length) throw new IOException("Android JNI 库长度越界");
                        digest.update(buffer, 0, count);
                    }
                    if (length != module.index.length || !MessageDigest.isEqual(digest.digest(), module.index.digest))
                        throw new IOException("Android JNI 库摘要不匹配");
                    // 使用应用 ClassLoader 的 native 搜索路径，兼容系统解压和 APK 内直接映射。
                    System.loadLibrary(name);
                    return;
                }
            }
        }
        if (module.index.format == ModuleFormat.EXTERNAL_MAGIC) {
            Path jar = applicationJar();
            Path file = jar.resolveSibling(jar.getFileName() + ".native")
                    .resolve(ResourcePaths.external(target, group, module.index.digest));
            load(file, module);
            return;
        }
        Path file = TempWorkspace.reserve(target);
        try {
            ModuleTransfer.verifiedCopy(module, file);
            load(file, module);
        } catch (IOException | RuntimeException | LinkageError error) {
            StagingCleanup.discardFailedFile(file, error);
            throw error;
        }
    }

    private static void load(Path file, ModuleSource module) throws IOException {
        module.index.verifyFile(file);
        try {
            System.load(file.toAbsolutePath().toString());
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("加载 JNI 模块失败 " + module.label() + " · " + file + " · " + error.getMessage(), error);
        }
    }

    static Path applicationJar() throws IOException {
        CodeSource source = NativeLibrary.class.getProtectionDomain().getCodeSource();
        URL location = source == null ? null : source.getLocation();
        if (location == null || !"file".equals(location.getProtocol())) {
            // 通过系统类加载器在外层 JAR 定位物理条目，避免依赖 Boot 的嵌套 URL 格式。
            String resource = ManifestRoot.classRoot() + NativeLibrary.class.getName().replace('.', '/') + ".class";
            URL entry = ClassLoader.getSystemResource(resource);
            if (entry != null && "jar".equals(entry.getProtocol()))
                location = ((JarURLConnection) entry.openConnection()).getJarFileURL();
        }
        if (location != null && "file".equals(location.getProtocol())) {
            try {
                Path file = Paths.get(location.toURI());
                if (Files.isRegularFile(file)) return file;
            } catch (URISyntaxException error) {
                throw new IOException("无法解析 JAR 所在路径", error);
            }
        }
        throw new IOException("无法定位应用 JAR，请从文件系统启动构建产物");
    }
}
