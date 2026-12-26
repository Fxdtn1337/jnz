package dev.jnz.frontend.transform;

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
            // Android 不提供 java.lang.management。反射保留桌面诊断并允许移动端正常执行。
            Class<?> factory = Class.forName("java.lang.management.ManagementFactory");
            Object bean = factory.getMethod("getRuntimeMXBean").invoke(null);
            Iterable<?> arguments = (Iterable<?>) Class.forName("java.lang.management.RuntimeMXBean")
                    .getMethod("getInputArguments").invoke(bean);
            for (Object item : arguments) {
                String arg = (String) item;
                if (arg.startsWith("-agentlib:jdwp") || arg.startsWith("-Xrunjdwp") || arg.equals("-Xdebug"))
                    value |= arg.hashCode() | 1;
            }
        } catch (Exception ignored) {
            return seed;
        }
        return value;
    }
}
