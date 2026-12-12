package dev.jnz.frontend.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.objectweb.asm.Opcodes.*;

/** 每个处理器无共享可变状态。处理器按注册顺序访问选中的应用方法。 */
abstract class Stage {
    abstract int apply(Unit u) throws Exception;

    static void replace(MethodNode m, AbstractInsnNode old, InsnList instructions) {
        m.instructions.insertBefore(old, instructions);
        m.instructions.remove(old);
    }

    static void ops(InsnList list, int... opcodes) {
        for (int op : opcodes) list.add(new InsnNode(op));
    }

    static MethodInsnNode call(String owner, MethodNode target) {
        return new MethodInsnNode(INVOKESTATIC, owner, target.name, target.desc, false);
    }
}
