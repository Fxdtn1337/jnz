package dev.jnz.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

/** 应用类初始化进入 JNI 绑定的入口。 */
public final class Bootstrap {
    private Bootstrap() {}

    public static String hostTarget() {
        return PlatformTarget.hostTarget();
    }

    public static synchronized void bind(Class<?> owner, int classId, MethodHandles.Lookup lookup) {
        bind(owner, classId, lookup, owner);
    }

    public static synchronized void bind(Class<?> owner, int classId, MethodHandles.Lookup lookup, Class<?> binding) {
        try {
            JarIntegrity.verifyOnce();
            if (binding != owner && (!owner.isInterface() || binding.getClassLoader() != owner.getClassLoader()
                    || !binding.getName().equals(owner.getName() + "$JnzMethods$" + classId)))
                throw new LinkageError("Invalid interface binding");
            SymbolicLinks.register(owner, lookup);
            BindingCache.bind(binding, classId);
        } catch (Exception error) {
            throw BindingFailure.describe(owner, error);
        }
    }

    private static MethodHandle resolve(Class<?> caller, int opcode, String owner, String name, String descriptor)
            throws Throwable {
        return SymbolicLinks.resolve(caller, opcode, owner, name, descriptor);
    }

    private static Object execute(MethodHandle target, long[] values, Object[] objects) throws Throwable {
        return SymbolicLinks.execute(target, values, objects);
    }

    private static long unbox(Object value, char type) {
        return SymbolicLinks.unbox(value, type);
    }
}
