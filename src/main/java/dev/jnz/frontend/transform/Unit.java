package dev.jnz.frontend.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.objectweb.asm.Opcodes.*;

import java.security.SecureRandom;
import java.util.function.Predicate;

final class Unit {
    final ClassNode owner;
    final List<MethodNode> methods = new ArrayList<>();
    final Map<MethodNode,SsaGraph> ssa = new IdentityHashMap<>();
    final Set<String> names = new HashSet<>();
    final Random random = new SecureRandom();
    final boolean whole;
    final boolean concrete;
    final Map<String, byte[]> additions;
    final String root;
    final Map<String, byte[]> entries;

    Unit(ClassNode owner, Predicate<MethodNode> filter, Map<String, byte[]> entries, String root,
         Map<String, byte[]> additions) {
        this.owner = owner;
        this.additions = additions;
        this.entries = entries;
        this.root = root;
        boolean all = true;
        for (MethodNode m : owner.methods) {
            names.add(m.name);
            if (!filter.test(m)) all = false;
            else if (m.instructions.size() != 0) methods.add(m);
        }
        for (FieldNode f : owner.fields) names.add(f.name);
        whole = all;
        concrete = (owner.access & (ACC_INTERFACE | ACC_ANNOTATION)) == 0;
    }

    String name(String role) {
        String id;
        do { id = "$jnz$" + role + "$" + Integer.toUnsignedString(random.nextInt(), 36); }
        while (!names.add(id));
        return id;
    }

    MethodNode helper(String role, String desc) {
        MethodNode method = new MethodNode(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, name(role), desc, null, null);
        owner.methods.add(method);
        return method;
    }

    MethodNode initializer() {
        for (MethodNode m : owner.methods) if (m.name.equals("<clinit>")) return m;
        MethodNode m = new MethodNode(ACC_STATIC, "<clinit>", "()V", null, null);
        m.instructions.add(new InsnNode(RETURN));
        owner.methods.add(m);
        return m;
    }

    void generate(String path, byte[] bytes) {
        if (entries.containsKey(root + path) || additions.putIfAbsent(root + path, bytes) != null)
            throw new IllegalArgumentException("生成条目冲突 " + path);
    }

    // 从本项目编译的 Java 8 方法取指令，产物无需依赖工具或附加运行库。
    MethodNode template(String key) throws java.io.IOException {
        ClassNode source = new ClassNode();
        try (java.io.InputStream in = Templates.class.getResourceAsStream("Templates.class")) {
            new ClassReader(in).accept(source, ClassReader.SKIP_DEBUG | ClassReader.EXPAND_FRAMES);
        }
        for (MethodNode m : source.methods) if (m.name.equals(key)) {
            m.name = name(key);
            m.access = ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC;
            owner.methods.add(m);
            return m;
        }
        throw new IllegalStateException(key);
    }
}
