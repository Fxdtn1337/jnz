package dev.jnz.runtime;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.Files;
import java.net.URISyntaxException;
import java.net.JarURLConnection;
import java.net.URL;
import java.security.CodeSource;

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
