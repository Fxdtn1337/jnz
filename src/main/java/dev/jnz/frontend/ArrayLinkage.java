package dev.jnz.frontend;

import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;

import java.util.Arrays;

import static org.objectweb.asm.Opcodes.*;

/** 数组操作的类型信息与分配方式。 */
final class ArrayLinkage {
    private static final Type OBJECT = Type.getType(Object.class);
    private static final Type INT = Type.INT_TYPE;
    private static final Type VOID = Type.VOID_TYPE;
    private static final Type[] ELEMENTS = {INT, Type.LONG_TYPE, Type.FLOAT_TYPE, Type.DOUBLE_TYPE,
            OBJECT, Type.BYTE_TYPE, Type.CHAR_TYPE, Type.SHORT_TYPE};
    // 对应 JVM NEWARRAY 的 atype 4 到 11。
    private static final String NEWARRAY_TYPES = "ZCFDBSIJ";

    private ArrayLinkage() {}

    static Linkage create(String name, AbstractInsnNode node) {
        int opcode = node.getOpcode();
        if (opcode >= IALOAD && opcode <= SALOAD) {
            Type element = ELEMENTS[opcode - IALOAD];
            Type array = opcode == BALOAD ? OBJECT : arrayOf(element);
            Type result = opcode >= BALOAD ? INT : element;
            return Linkage.nativeOperation(opcode, "array", arrayOf(element).getDescriptor(), result, array, INT);
        }
        if (opcode >= IASTORE && opcode <= SASTORE) {
            Type element = ELEMENTS[opcode - IASTORE];
            Type array = opcode == BASTORE ? OBJECT : arrayOf(element);
            Type value = opcode >= BASTORE ? INT : element;
            return Linkage.nativeOperation(opcode, "array", arrayOf(element).getDescriptor(), VOID, array, INT, value);
        }
        switch (opcode) {
            case NEWARRAY: {
                int type = ((IntInsnNode) node).operand;
                if (type < T_BOOLEAN || type > T_LONG) return null;
                Type array = Type.getType("[" + NEWARRAY_TYPES.charAt(type - T_BOOLEAN));
                return Linkage.nativeOperation(opcode, "array", array.getDescriptor(), array, INT);
            }
            case MULTIANEWARRAY: {
                MultiANewArrayInsnNode array = (MultiANewArrayInsnNode) node;
                Type[] dimensions = new Type[array.dims];
                Arrays.fill(dimensions, INT);
                Type result = Type.getType(array.desc);
                // 255 维超出 MethodHandle 参数槽上限，保留原 JVM 指令。
                if (array.dims >= 255) return new Linkage(name, node, result, dimensions);
                return Linkage.symbolic(opcode, array.desc, "array", Integer.toString(array.dims), result, dimensions);
            }
            case ARRAYLENGTH:
                return Linkage.nativeOperation(opcode, "array", "Ljava/lang/Object;", INT, OBJECT);
            default:
                return null;
        }
    }

    private static Type arrayOf(Type element) {
        return Type.getType("[" + element.getDescriptor());
    }

}
