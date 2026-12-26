package dev.jnz.runtime;

import java.util.Locale;

final class HostSystem {
    private HostSystem() {}

    static String target(String cpu) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        // ART 也报告 Linux。以当前进程的 os.arch 为准，不能用设备支持的第一种 ABI。
        if (os.startsWith("android") || (os.contains("linux") &&
                (System.getProperty("java.runtime.name", "").toLowerCase(Locale.ROOT).contains("android")
                || "Dalvik".equalsIgnoreCase(System.getProperty("java.vm.name"))
                || "ART".equalsIgnoreCase(System.getProperty("java.vm.name"))))) {
            return cpu + (cpu.equals("arm") ? "-linux-androideabi" : "-linux-android");
        }
        if (os.startsWith("windows")) return cpu + "-windows-gnu";
        if (os.contains("mac") || os.contains("darwin")) return cpu + "-macos";
        if (os.contains("linux")) return cpu + "-linux-" + LinuxAbi.value(cpu);
        throw new IllegalStateException("不支持的平台 " + os);
    }
}
