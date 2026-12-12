package dev.jnz.frontend.transform;

import java.lang.management.ManagementFactory;

/** 插入到目标类的方法均只引用 JDK 8。 */
final class Templates {
    private Templates() {}

    static String decode(String encoded, int key) {
        char[] chars = encoded.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            key = key * 1664525 + 1013904223;
            chars[i] ^= key >>> 16;
        }
        return new String(chars).intern();
    }

    static int material(int seed) {
        int value = seed;
        try {
            for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                if (arg.startsWith("-agentlib:jdwp") || arg.startsWith("-Xrunjdwp") || arg.equals("-Xdebug"))
                    value |= arg.hashCode() | 1;
            }
        } catch (SecurityException ignored) {
            return seed;
        }
        return value;
    }
}
