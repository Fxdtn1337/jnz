package dev.jnz.frontend.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.objectweb.asm.Opcodes.*;

/** 数字常量编码。 */
final class NumberBasicEncrypt extends Stage {
    int apply(Unit u) {
        int count = 0;
        for (MethodNode m : u.methods) {
            if (m.instructions.size() > 3500) continue;
            for (AbstractInsnNode n : m.instructions.toArray()) {
                int op = n.getOpcode();
                Object v = n instanceof LdcInsnNode ? ((LdcInsnNode)n).cst : null;
                if (op >= ICONST_M1 && op <= ICONST_5) v = op - ICONST_0;
                if (op == BIPUSH || op == SIPUSH) v = ((IntInsnNode)n).operand;
                if (op == LCONST_0 || op == LCONST_1) v = (long)(op - LCONST_0);
                if (op >= FCONST_0 && op <= FCONST_2) v = (float)(op - FCONST_0);
                if (op == DCONST_0 || op == DCONST_1) v = (double)(op - DCONST_0);
                if (!(v instanceof Number)) continue;
                InsnList out = new InsnList();
                if (v instanceof Long || v instanceof Double) {
                    long value = v instanceof Long ? (Long)v : Double.doubleToRawLongBits((Double)v);
                    long key = u.random.nextLong() | 1L;
                    out.add(new LdcInsnNode(Long.reverseBytes(value ^ key)));
                    out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Long", "reverseBytes", "(J)J", false));
                    out.add(new LdcInsnNode(key));
                    ops(out, LXOR);
                    if (v instanceof Double) out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Double",
                            "longBitsToDouble", "(J)D", false));
                } else {
                    int value = v instanceof Integer ? (Integer)v : Float.floatToRawIntBits((Float)v);
                    int key = u.random.nextInt() | 1;
                    out.add(new LdcInsnNode(Integer.reverseBytes(value ^ key)));
                    out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Integer", "reverseBytes", "(I)I", false));
                    out.add(new LdcInsnNode(key));
                    ops(out, IXOR);
                    if (v instanceof Float) out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Float",
                            "intBitsToFloat", "(I)F", false));
                }
                replace(m, n, out);
                count++;
            }
        }
        return count;
    }
}
