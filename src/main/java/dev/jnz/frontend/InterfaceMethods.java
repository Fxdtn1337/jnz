package dev.jnz.frontend;

import java.util.List;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import static org.objectweb.asm.Opcodes.*;

/** Interfaces retain the original dispatch contract. JNI declarations live in a package-local class. */
final class InterfaceMethods {
    private InterfaceMethods() {}

    static byte[] declarations(String name, List<Program> methods) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(V1_8, ACC_FINAL | ACC_SUPER | ACC_SYNTHETIC, name, null, "java/lang/Object", null);
        for (Program method : methods) {
            writer.visitMethod(ACC_STATIC | ACC_NATIVE | ACC_SYNTHETIC, method.nativeName,
                    method.nativeDesc, null, null).visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    static void delegate(MethodNode original, Program method) {
        int slot = 0;
        for (Type arg : Type.getArgumentTypes(method.nativeDesc)) {
            original.instructions.add(new VarInsnNode(arg.getOpcode(ILOAD), slot));
            slot += arg.getSize();
        }
        original.instructions.add(new MethodInsnNode(INVOKESTATIC, method.nativeOwner,
                method.nativeName, method.nativeDesc, false));
        Type result = Type.getReturnType(method.desc);
        original.instructions.add(new InsnNode(result.getOpcode(IRETURN)));
        original.maxStack = Math.max(slot, result.getSize());
        original.maxLocals = slot;
    }
}
