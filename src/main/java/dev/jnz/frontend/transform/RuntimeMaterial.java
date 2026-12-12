package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 两个分量在正常运行时反向更新。诊断状态只写入本类的私有字段，不中止业务。 */
final class RuntimeMaterial extends Stage {
    int apply(Unit u) throws Exception {
        if (!u.concrete || !u.whole || (u.owner.version & 65535) < V1_5) return 0;
        String a = field(u, "shareA", "J"), b = field(u, "shareB", "J");
        String key = field(u, "key", "J"), status = field(u, "status", "I");
        MethodNode test = u.template("material");
        MethodNode step = u.helper("step", "()V");
        step.access |= ACC_SYNCHRONIZED;
        InsnList code = step.instructions;
        long delta = u.random.nextLong() | 1;
        change(u, code, a, delta, LADD);
        change(u, code, b, delta, LSUB);
        code.add(new FieldInsnNode(GETSTATIC, u.owner.name, status, "I"));
        ops(code, ICONST_0);
        code.add(call(u.owner.name, test));
        ops(code, IOR, DUP);
        code.add(new FieldInsnNode(PUTSTATIC, u.owner.name, status, "I"));
        ops(code, I2L);
        code.add(new FieldInsnNode(GETSTATIC, u.owner.name, a, "J"));
        code.add(new FieldInsnNode(GETSTATIC, u.owner.name, b, "J"));
        ops(code, LADD, LXOR);
        code.add(new FieldInsnNode(PUTSTATIC, u.owner.name, key, "J"));
        ops(code, RETURN);

        InsnList init = new InsnList();
        for (String field : new String[]{a,b}) {
            init.add(new LdcInsnNode(u.random.nextLong()));
            init.add(new FieldInsnNode(PUTSTATIC, u.owner.name, field, "J"));
        }
        init.add(call(u.owner.name, step));
        u.initializer().instructions.insert(init);
        int count = 1;
        for (MethodNode m : u.methods) if (m.name.equals("<init>")) {
            // 仅在构造成功时更新，避免未初始化 this 以及父构造器参数里的嵌套 new。
            for (AbstractInsnNode n : m.instructions.toArray()) if (n.getOpcode() == RETURN) {
                m.instructions.insertBefore(n, call(u.owner.name, step));
                count++;
            }
        }
        return count;
    }

    private String field(Unit u, String role, String type) {
        String name = u.name(role);
        u.owner.fields.add(new FieldNode(ACC_STATIC | ACC_PRIVATE | ACC_SYNTHETIC | ACC_VOLATILE,
                name, type, null, null));
        return name;
    }

    private void change(Unit u, InsnList code, String field, long delta, int opcode) {
        code.add(new FieldInsnNode(GETSTATIC, u.owner.name, field, "J"));
        code.add(new LdcInsnNode(delta));
        ops(code, opcode);
        code.add(new FieldInsnNode(PUTSTATIC, u.owner.name, field, "J"));
    }
}
