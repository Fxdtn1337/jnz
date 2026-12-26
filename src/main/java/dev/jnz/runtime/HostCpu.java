package dev.jnz.runtime;

import java.util.Locale;

final class HostCpu {
    private HostCpu() {}

    static String value() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.equals("amd64") || arch.equals("x86_64")) return "x86_64";
        if (arch.equals("aarch64") || arch.equals("arm64") || arch.equals("arm64-v8a")) return "aarch64";
        if (arch.equals("x86") || arch.matches("i[3-6]86")) return "x86";
        if (arch.equals("arm") || arch.equals("armhf") || arch.equals("armeabi-v7a")
                || arch.equals("armv7") || arch.equals("armv7l") || arch.equals("armv8l")) return "arm";
        throw new IllegalStateException("不支持的 CPU " + arch);
    }
}
