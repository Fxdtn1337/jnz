package dev.jnz;

import java.util.Map;

/** 归档中的物理路径与 JVM 类路径分开处理，报告始终保留物理路径。 */
public enum JarLayout {
    PLAIN(""), SPRING_BOOT("BOOT-INF/classes/");

    public final String classRoot;

    JarLayout(String classRoot) {
        this.classRoot = classRoot;
    }

    public static JarLayout detect(Map<String, byte[]> entries) {
        // ZIP 可省略目录条目，不能只查找 BOOT-INF/classes/ 目录本身。
        boolean application = false, loader = false;
        for (String name : entries.keySet()) {
            if (SPRING_BOOT.applicationClass(name)) application = true;
            if (name.startsWith("org/springframework/boot/loader/") && name.endsWith(".class")
                    || name.startsWith("BOOT-INF/lib/") && name.endsWith(".jar")) loader = true;
            if (application && loader) return SPRING_BOOT;
        }
        return PLAIN;
    }

    public boolean applicationClass(String path) {
        return path.startsWith(classRoot) && path.endsWith(".class");
    }
}
