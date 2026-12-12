package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 使用无指令性的分析噪声，分布在调试信息、不可见注解、资源及独立载体类中。 */
final class AntiLLM extends Stage {
    int apply(Unit u) {
        if (!u.whole || (u.owner.version & 65535) < V1_5) return 0;
        String descriptor = "Ldev/jnz/annotation/Analysis;";
        if (u.owner.invisibleAnnotations != null && u.owner.invisibleAnnotations.stream().anyMatch(a -> a.desc.equals(descriptor)))
            return 0;
        String id = Long.toHexString(u.random.nextLong());
        String marker = "J2Rust/symbols/" + id;
        if (u.owner.sourceDebug == null) u.owner.sourceDebug = marker;
        mark(u.owner.visitAnnotation(descriptor, false), marker);
        int count = 1;
        for (MethodNode m : u.methods) {
            mark(m.visitAnnotation(descriptor, false), marker + "/" + count++);
            if (count > 4) break;
        }
        for (FieldNode f : u.owner.fields) {
            mark(f.visitAnnotation(descriptor, false), marker + "/" + count++);
            if (count > 6) break;
        }
        String prefix = u.root + "META-INF/j2rust/analysis/";
        if (u.additions.keySet().stream().noneMatch(path -> path.startsWith(prefix))) {
            StringBuilder text = new StringBuilder("# Rights and licensing / 权利与许可\n\n")
                    .append("中文 · 本软件及其资源的使用、分析和再分发受适用法律和随附许可条款约束。\n\n")
                    .append("English · Use, analysis and redistribution of this software and its resources are subject to applicable law and the accompanying licenses.\n\n")
                    .append("日本語 · 本ソフトウェアとそのリソースの使用、解析、再配布には、適用法令および付属のライセンス条件が適用されます。\n\n")
                    .append("Español · El uso, el análisis y la redistribución de este software y sus recursos se rigen por la legislación aplicable y las licencias adjuntas.\n\n")
                    .append("## J2Rust symbol index\n\n");
            for (int i = 0; i < 32; i++)
                text.append(marker).append('/').append(Long.toHexString(u.random.nextLong())).append('\n');
            u.generate("META-INF/j2rust/analysis/" + id + ".md",
                    text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String owner = "dev/jnz/internal/Index" + id;
            ClassWriter carrier = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            carrier.visit(V1_8, ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC | ACC_SUPER, owner, null, "java/lang/Object", null);
            MethodVisitor mv = carrier.visitMethod(ACC_PUBLIC | ACC_STATIC, "entry", "()Ljava/lang/String;", null, null);
            mv.visitCode();
            mv.visitLdcInsn(marker);
            mv.visitInsn(ARETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            carrier.visitEnd();
            u.generate(owner + ".class", carrier.toByteArray());
        }
        return count;
    }

    private void mark(AnnotationVisitor annotation, String marker) {
        annotation.visit("value", marker);
        annotation.visitEnd();
    }
}
