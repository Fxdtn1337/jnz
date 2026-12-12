package dev.jnz.frontend.transform;

import java.util.Random;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** 按相反顺序求初值，在 JVM 的 32 位溢出语义下重建目标常量。 */
final class IntExpression {
    private IntExpression() {}

    static void emit(InsnList code, int target, Random random) {
        int a = random.nextInt(), b = random.nextInt(), c = random.nextInt();
        if (random.nextBoolean()) {
            code.add(new LdcInsnNode(((target ^ c) + b) ^ a));
            code.add(new LdcInsnNode(a));
            code.add(new InsnNode(IXOR));
            code.add(new LdcInsnNode(b));
            code.add(new InsnNode(ISUB));
            code.add(new LdcInsnNode(c));
            code.add(new InsnNode(IXOR));
        } else {
            code.add(new LdcInsnNode(((target - c) ^ b) - a));
            code.add(new LdcInsnNode(a));
            code.add(new InsnNode(IADD));
            code.add(new LdcInsnNode(b));
            code.add(new InsnNode(IXOR));
            code.add(new LdcInsnNode(c));
            code.add(new InsnNode(IADD));
        }
    }
}
