package dev.jnz;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.IOException;
import java.util.*;

/** 把生成的字符串引导调用降为 DEX 可表示的静态解码调用。 */
final class AndroidClassAdapter {
    private AndroidClassAdapter() {}

    static void resourcePaths(Map<String, byte[]> entries, Map<String, String> paths) {
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) if (entry.getKey().endsWith(".class")) {
            ClassNode node = new ClassNode(); new ClassReader(entry.getValue()).accept(node, 0);
            boolean changed = false;
            for (FieldNode field : node.fields) if (field.value instanceof String && paths.containsKey(field.value)) {
                field.value = paths.get(field.value); changed = true;
            }
            for (MethodNode method : node.methods) for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LdcInsnNode && paths.containsKey(((LdcInsnNode) insn).cst)) {
                    ((LdcInsnNode) insn).cst = paths.get(((LdcInsnNode) insn).cst); changed = true;
                }
            }
            if (changed) {
                ClassWriter writer = new ClassWriter(0); node.accept(writer); entry.setValue(writer.toByteArray());
            }
        }
    }

    static void adapt(Map<String, byte[]> entries) throws IOException {
        Map<String, String> decoders = new HashMap<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) if (entry.getKey().endsWith(".class")) {
            ClassNode node = new ClassNode();
            new ClassReader(entry.getValue()).accept(node, ClassReader.SKIP_CODE);
            for (MethodNode method : node.methods) if (method.desc.equals("(Ljava/lang/String;I)Ljava/lang/String;")
                    && (method.access & Opcodes.ACC_STATIC) != 0) decoders.put(node.name, method.name);
        }
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) if (entry.getKey().endsWith(".class")) {
            ClassNode node = new ClassNode();
            new ClassReader(entry.getValue()).accept(node, 0);
            boolean changed = false;
            for (MethodNode method : node.methods) for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (!(insn instanceof InvokeDynamicInsnNode)) continue;
                InvokeDynamicInsnNode call = (InvokeDynamicInsnNode) insn;
                String decoder = decoders.get(call.bsm.getOwner());
                if (!call.desc.equals("()Ljava/lang/String;") || decoder == null || call.bsmArgs.length != 2
                        || !(call.bsmArgs[0] instanceof String) || !(call.bsmArgs[1] instanceof Integer)) continue;
                InsnList replacement = new InsnList();
                replacement.add(new LdcInsnNode(call.bsmArgs[0]));
                replacement.add(new LdcInsnNode(call.bsmArgs[1]));
                replacement.add(new MethodInsnNode(Opcodes.INVOKESTATIC, call.bsm.getOwner(), decoder,
                        "(Ljava/lang/String;I)Ljava/lang/String;", false));
                method.instructions.insertBefore(call, replacement);
                method.instructions.remove(call);
                changed = true;
            }
            if (changed) {
                ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                entry.setValue(writer.toByteArray());
            }
        }
    }
}
