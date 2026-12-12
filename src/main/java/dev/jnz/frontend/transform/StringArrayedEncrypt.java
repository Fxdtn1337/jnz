package dev.jnz.frontend.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.objectweb.asm.Opcodes.*;

/** 加密字符串数组。 */
final class StringArrayedEncrypt extends Stage {
    int apply(Unit u) throws Exception {
        // 只选择部分方法时，把初始化逻辑留在同包独立类中，不修改未选中的 <clinit>。
        Unit storage = u;
        if (!u.whole || !u.concrete) {
            ClassNode holder = new ClassNode();
            holder.visit(V1_8, ACC_FINAL | ACC_SUPER | ACC_SYNTHETIC, u.owner.name + u.name("pool"),
                    null, "java/lang/Object", null);
            storage = new Unit(holder, m -> true, u.entries, u.root, u.additions);
        }
        String field = u.name("strings");
        String desc = "[Ljava/lang/String;";
        Map<String,Integer> pool = new LinkedHashMap<>();
        int count = 0;
        List<MethodNode> sources = new ArrayList<>(u.methods);
        for (MethodNode m : u.methods) for (AbstractInsnNode n : m.instructions.toArray()) {
            if (!u.concrete || !(n instanceof InvokeDynamicInsnNode)) continue;
            MethodNode helper = ConcatRecipe.expand(u, (InvokeDynamicInsnNode)n);
            if (helper != null) {
                sources.add(helper);
                m.instructions.set(n, call(u.owner.name, helper));
            }
        }
        for (MethodNode m : sources) for (AbstractInsnNode n : m.instructions.toArray()) {
            if (!(n instanceof LdcInsnNode) || !(((LdcInsnNode)n).cst instanceof String)) continue;
            String text = (String)((LdcInsnNode)n).cst;
            InsnList out = new InsnList();
            // 加密后的单个 UTF-16 码元在 class 常量池中最多占三个字节。
            int offset = 0;
            do {
                int end = Math.min(offset + 21000, text.length());
                int index = pool.computeIfAbsent(text.substring(offset, end), k -> pool.size());
                out.add(new FieldInsnNode(GETSTATIC, storage.owner.name, field, desc));
                out.add(new LdcInsnNode(index));
                ops(out, AALOAD);
                if (offset != 0) out.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "concat",
                        "(Ljava/lang/String;)Ljava/lang/String;", false));
                offset = end;
            } while (offset < text.length());
            if (text.length() > 21000) out.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "intern",
                    "()Ljava/lang/String;", false));
            replace(m, n, out);
            count++;
        }
        if (count == 0) return 0;
        storage.owner.fields.add(new FieldNode(ACC_STATIC | (storage == u ? ACC_PRIVATE : 0) | ACC_FINAL | ACC_SYNTHETIC, field, desc, null, null));
        MethodNode decode = storage.template("decode");
        InsnList init = new InsnList();
        init.add(new LdcInsnNode(pool.size()));
        init.add(new TypeInsnNode(ANEWARRAY, "java/lang/String"));
        init.add(new FieldInsnNode(PUTSTATIC, storage.owner.name, field, desc));
        MethodNode fill = null;
        for (Map.Entry<String,Integer> item : pool.entrySet()) {
            if (item.getValue() % 512 == 0) {
                if (fill != null) ops(fill.instructions, RETURN);
                fill = storage.helper("fill", "()V");
                init.add(call(storage.owner.name, fill));
            }
            int seed = u.random.nextInt(), key = seed;
            char[] chars = item.getKey().toCharArray();
            for (int i = 0; i < chars.length; i++) {
                key = key * 1664525 + 1013904223;
                chars[i] ^= key >>> 16;
            }
            InsnList code = fill.instructions;
            code.add(new FieldInsnNode(GETSTATIC, storage.owner.name, field, desc));
            code.add(new LdcInsnNode(item.getValue()));
            code.add(new LdcInsnNode(new String(chars)));
            code.add(new LdcInsnNode(seed));
            code.add(call(storage.owner.name, decode));
            ops(code, AASTORE);
        }
        ops(fill.instructions, RETURN);
        storage.initializer().instructions.insert(init);
        if (storage != u) {
            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            storage.owner.accept(writer);
            u.generate(storage.owner.name + ".class", writer.toByteArray());
        }
        return count;
    }
}
