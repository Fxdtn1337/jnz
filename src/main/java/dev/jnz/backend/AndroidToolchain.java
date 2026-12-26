package dev.jnz.backend;

import dev.jnz.runtime.PlatformTarget;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 使用本地 NDK 的 Bionic 链接文件，构建过程不下载依赖。 */
public final class AndroidToolchain {
    private AndroidToolchain() {}

    public static String zigTarget(String target, int api) {
        return PlatformTarget.ANDROID.contains(target) ? target + "." + api : target;
    }

    public static String triple(String target) {
        switch (target) {
            case "arm-linux-androideabi": return "arm-linux-androideabi";
            case "x86-linux-android": return "i686-linux-android";
            default: return target;
        }
    }

    public static Path prebuilt(String configured) throws IOException {
        List<Path> roots = new ArrayList<>();
        if (configured != null && !configured.trim().isEmpty()) roots.add(Paths.get(configured));
        else {
            for (String key : Arrays.asList("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "JNZ_ANDROID_NDK")) {
                String value = System.getenv(key);
                if (value != null && !value.trim().isEmpty()) roots.add(Paths.get(value));
            }
            roots.add(Paths.get("out/tools/android/ndk"));
            try {
                Path jar = Paths.get(AndroidToolchain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                roots.add(jar.toAbsolutePath().resolveSibling("tools/android/ndk"));
            } catch (java.net.URISyntaxException ignored) { }
            for (String key : Arrays.asList("ANDROID_HOME", "ANDROID_SDK_ROOT")) {
                String value = System.getenv(key);
                if (value != null) addSdk(roots, Paths.get(value));
            }
            String local = System.getenv("LOCALAPPDATA");
            if (local != null) addSdk(roots, Paths.get(local, "Android", "Sdk"));
        }
        String host = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String tag = host.startsWith("windows") ? "windows-x86_64" : host.contains("mac") ? "darwin-x86_64" : "linux-x86_64";
        for (Path root : roots) {
            Path path = root.resolve("toolchains/llvm/prebuilt").resolve(tag).toAbsolutePath().normalize();
            if (Files.isDirectory(path.resolve("sysroot/usr/lib"))) return path;
        }
        throw new IOException("Android 编译需要本地 NDK，请设置 --android-ndk 或 ANDROID_NDK_HOME");
    }

    private static void addSdk(List<Path> roots, Path sdk) throws IOException {
        Path versions = sdk.resolve("ndk");
        if (!Files.isDirectory(versions)) return;
        List<Path> found = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(versions)) {
            for (Path path : stream) if (Files.isDirectory(path)) found.add(path);
        }
        found.sort(Comparator.comparing(path -> path.getFileName().toString(), Comparator.reverseOrder()));
        roots.addAll(found);
    }

    public static void configureZig(List<String> command, Path directory, String target, String ndk, int api)
            throws IOException {
        if (api < 21) throw new IOException("Android native 编译 API 至少为 21");
        Path sysroot = prebuilt(ndk).resolve("sysroot");
        Path lib = sysroot.resolve("usr/lib").resolve(triple(target)).resolve(Integer.toString(api));
        if (!Files.isRegularFile(lib.resolve("libc.so")) || !Files.isRegularFile(lib.resolve("crtbegin_so.o")))
            throw new IOException("NDK 缺少目标 " + target + " API " + api + " 的链接文件 " + lib);
        String config = "include_dir=" + sysroot.resolve("usr/include") + "\nsys_include_dir="
                + sysroot.resolve("usr/include").resolve(triple(target)) + "\ncrt_dir=" + lib
                + "\nmsvc_lib_dir=\nkernel32_lib_dir=\ngcc_dir=\n";
        Path file = directory.resolve("android-libc.conf");
        Files.write(file, config.getBytes(StandardCharsets.UTF_8));
        command.addAll(Arrays.asList("--libc", file.toString(), "-lc"));
    }

    public static String rustLinker(String ndk, String target, int api) throws IOException {
        String prefix = target.equals("arm-linux-androideabi") ? "armv7a-linux-androideabi" : triple(target);
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        Path linker = prebuilt(ndk).resolve("bin").resolve(prefix + api + "-clang" + (windows ? ".cmd" : ""));
        if (!Files.isRegularFile(linker)) throw new IOException("NDK 缺少链接器 " + linker);
        return linker.toString();
    }
}
