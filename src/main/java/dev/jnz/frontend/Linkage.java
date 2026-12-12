package dev.jnz.frontend;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.util.Set;

import static org.objectweb.asm.Opcodes.*;

/** 让 JVM 在原类的访问上下文中解析一条符号指令。方法的控制流和数据流仍由 native 执行。 */
public final class Linkage {
    public static final int OPCODE = 254;
    public static final int JVM_OPERATION = 0, ALLOCATE = 1, CONSTRUCT = 2;
    private static final int INTERN_LITERAL = 3, INTERN_EMPTY = 4;
    private static final int OWN_CLASS_LITERAL = 5;
    public static final int SYMBOLIC = 6, SYMBOLIC_NEW = 7;
    private static final Type NONE = Type.VOID_TYPE;
    private static final Type OBJECT = Type.getType(Object.class);
    public final String name, descriptor;
    public final int mode;
    public final String symbolicOwner;
    public final int symbolicOpcode;
    private final AbstractInsnNode instruction;
    private final Type output;
    private final Type[] inputs;

    Linkage(String name, AbstractInsnNode instruction, Type output, Type... inputs) {
        this(JVM_OPERATION, name, Type.getMethodDescriptor(output, inputs), instruction, output, inputs);
    }

    private Linkage(int mode, String name, String descriptor, AbstractInsnNode instruction, Type output, Type... inputs) {
        this(mode, name, descriptor, instruction, output, null, 0, inputs);
    }

    private Linkage(int mode, String name, String descriptor, AbstractInsnNode instruction, Type output,
                    String symbolicOwner, int symbolicOpcode, Type... inputs) {
        this.mode = mode;
        this.name = name;
        this.instruction = instruction;
        this.output = output;
        this.inputs = inputs;
        this.descriptor = descriptor;
        this.symbolicOwner = symbolicOwner;
        this.symbolicOpcode = symbolicOpcode;
    }

    public Type[] argumentTypes() { return inputs.clone(); }
    public Type resultType() { return output; }
    public boolean emitsJava() { return mode == JVM_OPERATION || mode == ALLOCATE; }

    static Linkage nativeOperation(int mode, String name, String descriptor, Type output, Type... inputs) {
        return new Linkage(mode, name, descriptor, null, output, inputs);
    }

    static Linkage symbolic(int opcode, String owner, String name, String descriptor, Type output, Type... inputs) {
        return new Linkage(opcode == NEW ? SYMBOLIC_NEW : SYMBOLIC, name, descriptor, null, output, owner, opcode, inputs);
    }

    static Linkage create(AbstractInsnNode instruction, String caller, String name, Set<String> occupied,
                          NativeMembers members) {
        int op = instruction.getOpcode();
        while (occupied.contains(name)) name += "$";
        if (op == ANEWARRAY) {
            String component = ((TypeInsnNode) instruction).desc;
            Type result = Type.getType("[" + Type.getObjectType(component).getDescriptor());
            return symbolic(ANEWARRAY, component, "array", result.getDescriptor(), result, Type.INT_TYPE);
        }
        Linkage array = ArrayLinkage.create(name, instruction);
        if (array != null) return array;
        if (instruction instanceof FieldInsnNode) {
            FieldInsnNode field = (FieldInsnNode) instruction;
            Type owner = Type.getObjectType(field.owner);
            Type value = Type.getType(field.desc);
            boolean instance = op == GETFIELD || op == PUTFIELD;
            boolean write = op == PUTSTATIC || op == PUTFIELD;
            Type result = write ? NONE : value;
            Type[] args = instance ? (write ? new Type[]{owner, value} : new Type[]{owner})
                    : (write ? new Type[]{value} : new Type[0]);
            if (members.field(field)) return nativeOperation(op, field.name, field.desc, result, args);
            return symbolic(op, field.owner, field.name, field.desc, result, args);
        }
        if (instruction instanceof MethodInsnNode) {
            MethodInsnNode method = (MethodInsnNode) instruction;
            boolean callerBridge = needsCallerBridge(method);
            if (!callerBridge && isContextSensitive(method)) return null;
            Type[] params = Type.getArgumentTypes(method.desc);
            Type result = Type.getReturnType(method.desc);
            boolean direct = members.method(method, params);
            if (op == INVOKESTATIC) {
                if (callerBridge) return new Linkage(name, instruction, result, params);
                return direct ? nativeOperation(op, method.name, method.desc, result, params)
                        : symbolic(op, method.owner, method.name, method.desc, result, params);
            }
            Type[] inputs = new Type[params.length + 1];
            boolean constructor = op == INVOKESPECIAL && method.name.equals("<init>");
            inputs[0] = Type.getObjectType(op == INVOKESPECIAL ? caller : method.owner);
            System.arraycopy(params, 0, inputs, 1, params.length);
            if (constructor) return new Linkage(CONSTRUCT, method.owner, method.desc, null, NONE, inputs);
            if (direct) return nativeOperation(op, method.name, method.desc, result, inputs);
            if (callerBridge || isPolymorphic(method))
                return new Linkage(name, instruction, result, inputs);
            return symbolic(op, method.owner, method.name, method.desc, result, inputs);
        }
        if (op == NEW) return symbolic(NEW, ((TypeInsnNode) instruction).desc, "new", "()V", Type.getType(Class.class));
        if (op == CHECKCAST || op == INSTANCEOF) {
            String target = ((TypeInsnNode) instruction).desc;
            Type result = op == CHECKCAST ? Type.getObjectType(target) : Type.INT_TYPE;
            if (op == INSTANCEOF && caller.equals(target))
                return nativeOperation(op, target, "Ljava/lang/Object;", result, OBJECT);
            return symbolic(op, target, "type", result.getDescriptor(), result, OBJECT);
        }
        if (instruction instanceof InvokeDynamicInsnNode) {
            InvokeDynamicInsnNode call = (InvokeDynamicInsnNode) instruction;
            if (members.generatedLiteral(call)) return symbolic(201, "java/lang/String", (String) call.bsmArgs[0],
                    call.bsmArgs[1].toString(), Type.getType(String.class));
            return new Linkage(name, instruction, Type.getReturnType(call.desc), Type.getArgumentTypes(call.desc));
        }
        if (instruction instanceof LdcInsnNode) {
            Object value = ((LdcInsnNode) instruction).cst;
            if (value instanceof String) {
                String literal = (String) value;
                return nativeOperation(literal.isEmpty() ? INTERN_EMPTY : INTERN_LITERAL,
                        literal.isEmpty() ? "empty" : literal, "Ljava/lang/String;", Type.getType(String.class));
            }
            if (value instanceof ConstantDynamic)
                return new Linkage(name, instruction, Type.getType(((ConstantDynamic) value).getDescriptor()));
            if (value instanceof Handle)
                return new Linkage(name, instruction, Type.getObjectType("java/lang/invoke/MethodHandle"));
            if (value instanceof Type) {
                Type type = (Type) value;
                int sort = type.getSort();
                if (sort == Type.OBJECT && caller.equals(type.getInternalName()))
                    return nativeOperation(OWN_CLASS_LITERAL, caller, "Ljava/lang/Class;", Type.getType(Class.class));
                if (sort == Type.OBJECT || sort == Type.ARRAY)
                    return classToken(type.getInternalName());
                if (sort == Type.METHOD)
                    return new Linkage(name, instruction, Type.getObjectType("java/lang/invoke/MethodType"));
            }
        }
        return null;
    }

    static Linkage classToken(String owner) {
        Type type = Type.getType(Class.class);
        return symbolic(LDC, owner, "class", type.getDescriptor(), type);
    }

    // Keep the application class as the immediate JVM caller for module/resource checks.
    private static boolean needsCallerBridge(MethodInsnNode method) {
        if (method.getOpcode() == INVOKESTATIC) {
            return (method.owner.equals("java/lang/invoke/MethodHandles") && method.name.equals("lookup"))
                    || (method.owner.equals("java/lang/Class") && method.name.equals("forName"));
        }
        if (method.getOpcode() == INVOKEVIRTUAL && method.owner.equals("java/lang/reflect/Method")
                && method.name.equals("invoke")) return true;
        if (method.getOpcode() == INVOKEVIRTUAL && method.owner.equals("java/lang/ClassLoader")) {
            return method.name.equals("getResource") || method.name.equals("getResources")
                    || method.name.equals("getResourceAsStream");
        }
        if (method.getOpcode() != INVOKEVIRTUAL || !method.owner.equals("java/lang/Class")) return false;
        switch (method.name) {
            case "getMethod": case "getDeclaredMethod": case "getConstructor": case "getDeclaredConstructor":
            case "getField": case "getDeclaredField": case "getClassLoader":
            case "getResource": case "getResourceAsStream":
            case "getDeclaringClass": case "getEnclosingClass": case "getEnclosingMethod":
            case "getEnclosingConstructor": case "getNestHost": case "getNestMembers":
            case "isNestmateOf": case "getPermittedSubclasses": return true;
            default: return false;
        }
    }

    private static boolean isContextSensitive(MethodInsnNode method) {
        if (isPolymorphic(method)) return false;
        if (method.getOpcode() == INVOKESPECIAL && method.name.equals("<init>")
                && (method.owner.equals("java/lang/invoke/ConstantCallSite")
                || method.owner.equals("java/lang/invoke/MutableCallSite")
                || method.owner.equals("java/lang/invoke/VolatileCallSite"))) return false;
        if (method.getOpcode() == INVOKESTATIC) {
            // Array and modifier operations depend on their explicit arguments only.
            if (method.owner.equals("java/lang/reflect/Array") || method.owner.equals("java/lang/reflect/Modifier"))
                return false;
            if (method.owner.equals("java/lang/invoke/MethodType")) {
                return !method.name.equals("methodType") && !method.name.equals("genericMethodType")
                        && !method.name.equals("fromMethodDescriptorString");
            }
            if (method.owner.equals("java/lang/invoke/MethodHandles")) {
                switch (method.name) {
                    case "identity": case "constant": case "zero": case "empty":
                    case "arrayConstructor": case "arrayLength": case "arrayElementGetter":
                    case "arrayElementSetter": case "arrayElementVarHandle":
                    case "insertArguments": case "dropArguments": case "dropArgumentsToMatch":
                    case "permuteArguments": case "filterArguments": case "filterReturnValue":
                    case "collectArguments": case "foldArguments": case "explicitCastArguments":
                    case "guardWithTest": case "catchException": case "throwException": case "tryFinally":
                    case "loop": case "countedLoop": case "iteratedLoop": case "whileLoop": case "doWhileLoop":
                    case "tableSwitch": case "dropReturn": return false;
                    default: return true;
                }
            }
        }
        if (method.getOpcode() == INVOKEVIRTUAL || method.getOpcode() == INVOKEINTERFACE) {
            if (isMetadataQuery(method.owner, method.name)) return false;
        }
        if (method.getOpcode() == INVOKEVIRTUAL) {
            if (method.owner.equals("java/lang/invoke/SerializedLambda")) {
                switch (method.name) {
                    case "getCapturingClass": case "getFunctionalInterfaceClass":
                    case "getFunctionalInterfaceMethodName": case "getFunctionalInterfaceMethodSignature":
                    case "getImplClass": case "getImplMethodName": case "getImplMethodSignature":
                    case "getImplMethodKind": case "getInstantiatedMethodType":
                    case "getCapturedArgCount": case "getCapturedArg": return false;
                    default: return true;
                }
            }
            if (method.owner.equals("java/lang/reflect/InvocationTargetException")
                    && (method.name.equals("getCause") || method.name.equals("getTargetException"))) return false;
            if (method.owner.equals("java/lang/invoke/MethodHandles$Lookup")) {
                switch (method.name) {
                    case "lookupClass": case "lookupModes": case "findStatic": case "findVirtual":
                    case "findConstructor": case "findGetter": case "findStaticGetter": return false;
                    default: return true;
                }
            }
            if (method.owner.equals("java/lang/Class")) {
                switch (method.name) {
                    case "getName": case "getSimpleName": case "getCanonicalName": case "getTypeName":
                    case "isArray": case "isInterface": case "isPrimitive": case "isEnum":
                    case "isAnnotation": case "isSynthetic": case "isInstance": case "isAssignableFrom":
                    case "getComponentType": case "getSuperclass": case "getInterfaces":
                    case "getModifiers": case "cast": case "asSubclass":
                    case "isRecord": case "isSealed": case "isHidden": case "getPackageName":
                    case "getEnumConstants": case "isAnonymousClass": case "isLocalClass":
                    case "isMemberClass": case "descriptorString": case "arrayType": case "componentType":
                    case "getGenericSuperclass": case "getGenericInterfaces": case "getTypeParameters":
                    case "getAnnotatedSuperclass": case "getAnnotatedInterfaces": case "toGenericString":
                    case "getRecordComponents": case "getModule": case "describeConstable":
                    case "desiredAssertionStatus": case "getPackage": case "toString":
                        return false;
                    default: return true;
                }
            }
            if (method.owner.equals("java/lang/invoke/MethodType")) {
                switch (method.name) {
                    case "parameterCount": case "parameterType": case "parameterArray": case "parameterList":
                    case "returnType": case "changeReturnType": case "changeParameterType":
                    case "hasPrimitives": case "hasWrappers": case "toMethodDescriptorString":
                    case "appendParameterTypes": case "insertParameterTypes": case "dropParameterTypes":
                    case "lastParameterType": case "erase": case "generic": case "wrap": case "unwrap":
                    case "descriptorString": case "describeConstable": case "equals": case "hashCode": case "toString":
                        return false;
                    default: return true;
                }
            }
            if (method.owner.equals("java/lang/invoke/MethodHandle")) {
                switch (method.name) {
                    case "type": case "isVarargsCollector": case "asFixedArity": case "asType":
                    case "asCollector": case "asSpreader": case "asVarargsCollector": case "bindTo":
                    case "withVarargs": case "invokeWithArguments": return false;
                    default: return true;
                }
            }
            if (method.owner.equals("java/lang/invoke/VarHandle")) {
                switch (method.name) {
                    case "varType": case "coordinateTypes": case "accessModeType": case "isAccessModeSupported":
                    case "hasInvokeExactBehavior": case "withInvokeExactBehavior": case "withInvokeBehavior":
                        return false;
                    default: return true;
                }
            }
        }
        // JNI adds one native frame and this gateway adds a Java frame; keep known stack-sensitive calls in Java.
        return method.owner.startsWith("java/lang/invoke/") || method.owner.startsWith("java/lang/reflect/")
                || method.owner.equals("java/lang/Class") || method.owner.equals("java/lang/ClassLoader")
                || method.owner.startsWith("jdk/internal/reflect/") || method.owner.startsWith("sun/reflect/");
    }

    private static boolean isPolymorphic(MethodInsnNode method) {
        if (method.getOpcode() != INVOKEVIRTUAL) return false;
        if (method.owner.equals("java/lang/invoke/MethodHandle"))
            return method.name.equals("invoke") || method.name.equals("invokeExact");
        return method.owner.equals("java/lang/invoke/VarHandle") && isVarHandleAccess(method.name);
    }

    /** 这些查询只读公开的类型信息，不改变反射对象的访问权限。 */
    private static boolean isMetadataQuery(String owner, String name) {
        if (!owner.equals("java/lang/Class") && !owner.startsWith("java/lang/reflect/")) return false;
        switch (name) {
            case "getAnnotation": case "getAnnotations": case "getAnnotationsByType":
            case "getDeclaredAnnotation": case "getDeclaredAnnotations": case "getDeclaredAnnotationsByType":
            case "isAnnotationPresent": return true;
            default: break;
        }
        if (owner.equals("java/lang/Class")) return false;
        switch (owner) {
            case "java/lang/reflect/Type": case "java/lang/reflect/ParameterizedType":
            case "java/lang/reflect/TypeVariable": case "java/lang/reflect/WildcardType":
            case "java/lang/reflect/GenericArrayType": case "java/lang/reflect/GenericDeclaration":
            case "java/lang/reflect/AnnotatedType": case "java/lang/reflect/AnnotatedArrayType":
            case "java/lang/reflect/AnnotatedParameterizedType": case "java/lang/reflect/AnnotatedTypeVariable":
            case "java/lang/reflect/AnnotatedWildcardType":
                return name.startsWith("get") || name.equals("toString");
            case "java/lang/reflect/Member": case "java/lang/reflect/Method": case "java/lang/reflect/Constructor":
            case "java/lang/reflect/Parameter": case "java/lang/reflect/Field": case "java/lang/reflect/Executable":
            case "java/lang/reflect/RecordComponent":
                switch (name) {
                    case "getName": case "getModifiers": case "getType": case "getGenericType":
                    case "getAnnotatedType": case "getDeclaringClass": case "getDeclaringRecord":
                    case "getReturnType": case "getGenericReturnType": case "getAnnotatedReturnType":
                    case "getParameterCount": case "getParameterTypes": case "getGenericParameterTypes":
                    case "getParameters": case "getParameterAnnotations": case "getAnnotatedParameterTypes":
                    case "getExceptionTypes": case "getGenericExceptionTypes": case "getTypeParameters":
                    case "isSynthetic": case "isBridge": case "isVarArgs": case "isDefault":
                    case "isEnumConstant": case "isImplicit": case "isNamePresent":
                    case "toGenericString": case "toString": return true;
                    default: return false;
                }
            default: return false;
        }
    }

    /** VarHandle 探测和更新使用调用点描述符，交给同一个 JVM 符号指令链接。 */
    private static boolean isVarHandleAccess(String name) {
        switch (name) {
            case "get": case "set":
            case "getVolatile": case "setVolatile":
            case "getOpaque": case "setOpaque":
            case "getAcquire": case "setRelease":
            case "compareAndSet":
            case "compareAndExchange": case "compareAndExchangeAcquire": case "compareAndExchangeRelease":
            case "weakCompareAndSetPlain": case "weakCompareAndSet":
            case "weakCompareAndSetAcquire": case "weakCompareAndSetRelease":
            case "getAndSet": case "getAndSetAcquire": case "getAndSetRelease":
            case "getAndAdd": case "getAndAddAcquire": case "getAndAddRelease":
            case "getAndBitwiseOr": case "getAndBitwiseOrAcquire": case "getAndBitwiseOrRelease":
            case "getAndBitwiseAnd": case "getAndBitwiseAndAcquire": case "getAndBitwiseAndRelease":
            case "getAndBitwiseXor": case "getAndBitwiseXorAcquire": case "getAndBitwiseXorRelease":
                return true;
            default:
                return false;
        }
    }

    void write(ClassVisitor outputClass) {
        if (!emitsJava()) return;
        MethodVisitor method = outputClass.visitMethod(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                name, descriptor, null, null);
        method.visitCode();
        int locals = 0;
        for (Type arg : inputs) {
            method.visitVarInsn(arg.getOpcode(ILOAD), locals);
            locals += arg.getSize();
        }
        instruction.accept(method);
        method.visitInsn(output.getOpcode(IRETURN));
        method.visitMaxs(Math.max(locals, output.getSize()), locals);
        method.visitEnd();
    }
}
