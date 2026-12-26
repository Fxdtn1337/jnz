package dev.jnz.runtime;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** 将当前 JVM 的架构和平台规范化为 Zig 目标。 */
public final class PlatformTarget {
    private PlatformTarget() {}

    // 编译器、工作台、验包和随 JAR 分发的 Loader 共用同一组合法组合。
    public static final Set<String> ANDROID = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "aarch64-linux-android", "arm-linux-androideabi", "x86_64-linux-android", "x86-linux-android")));
    public static final Set<String> SUPPORTED = supported();

    private static Set<String> supported() {
        Set<String> targets = new LinkedHashSet<>(Arrays.asList(
                "x86_64-windows-gnu", "aarch64-windows-gnu", "x86_64-linux-gnu", "aarch64-linux-gnu",
                "x86_64-linux-musl", "aarch64-linux-musl", "x86_64-macos", "aarch64-macos"));
        targets.addAll(ANDROID);
        return Collections.unmodifiableSet(targets);
    }

    public static String androidAbi(String target) {
        switch (target) {
            case "aarch64-linux-android": return "arm64-v8a";
            case "arm-linux-androideabi": return "armeabi-v7a";
            case "x86_64-linux-android": return "x86_64";
            case "x86-linux-android": return "x86";
            default: throw new IllegalArgumentException("不支持的 Android 目标 " + target);
        }
    }

    static String hostTarget() {
        String target = HostSystem.target(HostCpu.value());
        if (!SUPPORTED.contains(target)) throw new IllegalStateException("不支持的平台组合 " + target);
        return target;
    }

    public static String libraryExtension(String target) {
        if (target.endsWith("-macos")) return ".dylib";
        if (target.endsWith("-windows-gnu")) return ".dll";
        return ".so";
    }
}
