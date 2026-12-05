package dev.jnz.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.ConcurrentHashMap;

/** Shared, access-checked resolver for ordinary JVM symbolic operations. */
final class SymbolicLinks {
    private static final ConcurrentHashMap<Class<?>, MethodHandles.Lookup> CALLERS = new ConcurrentHashMap<>();
    private static final Method ACCESS_CLASS = accessMethod();
    private SymbolicLinks() {}

    static void register(Class<?> owner, MethodHandles.Lookup lookup) {
        if (lookup.lookupClass() != owner || owner.getClassLoader() != SymbolicLinks.class.getClassLoader())
            throw new LinkageError("Invalid JNI linkage context");
        CALLERS.putIfAbsent(owner, lookup);
    }

    static MethodHandle resolve(Class<?> caller, int opcode, String owner, String name, String descriptor)
            throws Throwable {
        MethodHandles.Lookup lookup = CALLERS.get(caller);
        if (lookup == null) throw new LinkageError("Missing JNI linkage context");
        ClassLoader loader = caller.getClassLoader();
        try {
            if (opcode == 201) return MethodHandles.constant(String.class,
                    StringMask.reveal(name, Integer.parseInt(descriptor)).intern());
            Class<?> target = Class.forName(owner.replace('/', '.'), false, loader);
            if (opcode == 18 || opcode == 187 || opcode == 189 || opcode == 192 || opcode == 193) {
                checkType(lookup, target);
                if (opcode == 187) {
                    if (target.isInterface() || Modifier.isAbstract(target.getModifiers()))
                        throw new InstantiationError(target.getName());
                    Class.forName(target.getName(), true, loader);
                }
                if (opcode == 18 || opcode == 187) return MethodHandles.constant(Class.class, target);
                if (opcode == 189) return MethodHandles.insertArguments(lookup.findStatic(java.lang.reflect.Array.class,
                        "newInstance", MethodType.methodType(Object.class, Class.class, int.class)), 0, target);
                if (opcode == 192) return MethodHandles.identity(target)
                        .asType(MethodType.methodType(Object.class, Object.class));
                return lookup.findVirtual(Class.class, "isInstance", MethodType.methodType(boolean.class, Object.class))
                        .bindTo(target);
            }
            if (opcode >= 178 && opcode <= 181) {
                Class<?> type = MethodType.fromMethodDescriptorString("()" + descriptor, loader).returnType();
                switch (opcode) {
                    case 178: return lookup.findStaticGetter(target, name, type);
                    case 179: return lookup.findStaticSetter(target, name, type);
                    case 180: return lookup.findGetter(target, name, type);
                    default: return lookup.findSetter(target, name, type);
                }
            }
            MethodType type = MethodType.fromMethodDescriptorString(descriptor, loader);
            switch (opcode) {
                case 182: case 185: return lookup.findVirtual(target, name, type).asFixedArity();
                case 183: return lookup.findSpecial(target, name, type, caller).asFixedArity();
                case 184: return lookup.findStatic(target, name, type).asFixedArity();
                default: throw new LinkageError("Unsupported symbolic operation");
            }
        } catch (ClassNotFoundException error) {
            throw (NoClassDefFoundError) new NoClassDefFoundError(owner).initCause(error);
        } catch (NoSuchMethodException error) {
            throw (NoSuchMethodError) new NoSuchMethodError(owner + "." + name + descriptor).initCause(error);
        } catch (NoSuchFieldException error) {
            throw (NoSuchFieldError) new NoSuchFieldError(owner + "." + name).initCause(error);
        } catch (IllegalAccessException error) {
            throw (IllegalAccessError) new IllegalAccessError(error.getMessage()).initCause(error);
        }
    }

    private static Method accessMethod() {
        try { return MethodHandles.Lookup.class.getMethod("accessClass", Class.class); }
        catch (NoSuchMethodException ignored) { return null; }
    }

    private static void checkType(MethodHandles.Lookup lookup, Class<?> target) throws Throwable {
        if (ACCESS_CLASS != null) {
            try { ACCESS_CLASS.invoke(lookup, target); }
            catch (InvocationTargetException error) { throw error.getCause(); }
            return;
        }
        while (target.isArray()) target = target.getComponentType();
        Class<?> caller = lookup.lookupClass();
        if (target.isPrimitive() || Modifier.isPublic(target.getModifiers())) return;
        if (caller.getClassLoader() != target.getClassLoader()
                || !packageName(caller).equals(packageName(target))) throw new IllegalAccessException(target.getName());
    }

    private static String packageName(Class<?> type) {
        String name = type.getName();
        return name.substring(0, Math.max(0, name.lastIndexOf('.')));
    }

    static Object execute(MethodHandle target, long[] values, Object[] objects) throws Throwable {
        MethodType type = target.type();
        if (type.parameterCount() != values.length || values.length != objects.length)
            throw new LinkageError("Invalid JNI linkage arguments");
        for (int i = 0; i < values.length; i++) {
            Class<?> parameter = type.parameterType(i);
            long bits = values[i];
            if (parameter == boolean.class) objects[i] = (bits & 1) != 0;
            else if (parameter == byte.class) objects[i] = (byte) bits;
            else if (parameter == char.class) objects[i] = (char) bits;
            else if (parameter == short.class) objects[i] = (short) bits;
            else if (parameter == int.class) objects[i] = (int) bits;
            else if (parameter == long.class) objects[i] = bits;
            else if (parameter == float.class) objects[i] = Float.intBitsToFloat((int) bits);
            else if (parameter == double.class) objects[i] = Double.longBitsToDouble(bits);
        }
        return target.invokeWithArguments(objects);
    }

    static long unbox(Object value, char type) {
        switch (type) {
            case 'Z': return (Boolean) value ? 1 : 0;
            case 'C': return (Character) value;
            case 'F': return Integer.toUnsignedLong(Float.floatToRawIntBits((Float) value));
            case 'D': return Double.doubleToRawLongBits((Double) value);
            case 'J': return ((Number) value).longValue();
            case 'I':
                if (value instanceof Boolean) return (Boolean) value ? 1 : 0; // JVM instanceof pushes an int.
                return Integer.toUnsignedLong(((Number) value).intValue());
            case 'B': case 'S': return Integer.toUnsignedLong(((Number) value).intValue());
            default: throw new LinkageError("Invalid JNI linkage result");
        }
    }
}
