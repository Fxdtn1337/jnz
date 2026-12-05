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

    private static Linkage symbolic(int opcode, String owner, String name, String descriptor, Type output, Type... inputs) {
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
            if (isContextSensitive(method)) return null;
            Type[] params = Type.getArgumentTypes(method.desc);
            Type result = Type.getReturnType(method.desc);
            boolean direct = members.method(method, params);
            if (op == INVOKESTATIC) return direct ? nativeOperation(op, method.name, method.desc, result, params)
                    : symbolic(op, method.owner, method.name, method.desc, result, params);
            Type[] inputs = new Type[params.length + 1];
            boolean constructor = op == INVOKESPECIAL && method.name.equals("<init>");
            inputs[0] = Type.getObjectType(op == INVOKESPECIAL ? caller : method.owner);
            System.arraycopy(params, 0, inputs, 1, params.length);
            if (constructor) return new Linkage(CONSTRUCT, method.owner, method.desc, null, NONE, inputs);
            if (direct) return nativeOperation(op, method.name, method.desc, result, inputs);
            if (method.owner.startsWith("java/lang/invoke/")) return new Linkage(name, instruction, result, inputs);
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

    private static boolean isContextSensitive(MethodInsnNode method) {
        if (method.getOpcode() == INVOKEVIRTUAL) {
            if (method.owner.equals("java/lang/invoke/MethodHandle")
                    && (method.name.equals("invokeExact") || method.name.equals("invoke"))) return false;
            if (method.owner.equals("java/lang/invoke/VarHandle") && isVarHandleAccess(method.name)) return false;
        }
        // JNI adds one native frame and this gateway adds a Java frame; keep known stack-sensitive calls in Java.
        return method.owner.startsWith("java/lang/invoke/") || method.owner.startsWith("java/lang/reflect/")
                || method.owner.equals("java/lang/Class") || method.owner.equals("java/lang/ClassLoader")
                || method.owner.startsWith("jdk/internal/reflect/") || method.owner.startsWith("sun/reflect/");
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
