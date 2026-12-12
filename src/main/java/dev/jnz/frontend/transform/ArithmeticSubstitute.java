package dev.jnz.frontend.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.objectweb.asm.Opcodes.*;

/** 算术替换。 */
final class ArithmeticSubstitute extends Stage {
    int apply(Unit u) {
        int count = 0;
        for (MethodNode m : u.methods) {
            if (m.instructions.size() > 6000) continue;
            for (AbstractInsnNode n : m.instructions.toArray()) {
                InsnList out = new InsnList();
                switch (n.getOpcode()) {
                    case IADD: ops(out, INEG, ISUB); break;
                    case ISUB: ops(out, INEG, IADD); break;
                    case LADD: ops(out, LNEG, LSUB); break;
                    case LSUB: ops(out, LNEG, LADD); break;
                    case INEG: ops(out, ICONST_M1, IXOR, ICONST_1, IADD); break;
                    case IXOR: ops(out, DUP2, IOR, DUP_X2, POP, IAND, ISUB); break;
                    case IAND: case IOR:
                        ops(out, ICONST_M1, IXOR, SWAP, ICONST_M1, IXOR,
                                n.getOpcode() == IAND ? IOR : IAND, ICONST_M1, IXOR);
                        break;
                    default: continue;
                }
                replace(m, n, out);
                count++;
            }
        }
        return count;
    }
}
