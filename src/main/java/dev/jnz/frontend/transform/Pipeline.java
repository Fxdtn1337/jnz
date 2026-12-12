package dev.jnz.frontend.transform;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.objectweb.asm.Opcodes.*;

import dev.jnz.JarLayout;
import dev.jnz.InspectionProgress;
import dev.jnz.frontend.ConstantPoolSafety;
import dev.jnz.frontend.MethodSelector;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicVerifier;
import java.io.IOException;

/** 只在所有类写回并通过数据流检查后提交，出错时不覆盖原条目。 */
public final class Pipeline {
    private Pipeline() {}

    public static Map<String,Integer> apply(Map<String,byte[]> entries, String include, String exclude,
                                             Set<Transform> passes) throws IOException {
        return apply(entries, include, exclude, passes, InspectionProgress.NONE);
    }

    public static Map<String,Integer> apply(Map<String,byte[]> entries, String include, String exclude,
                                            Set<Transform> passes, InspectionProgress progress) throws IOException {
        Map<String,Integer> counts = new LinkedHashMap<>();
        if (passes.isEmpty()) return counts;
        for (Transform pass : passes) counts.put(pass.name(), 0);
        MethodSelector selector = new MethodSelector(include, exclude);
        String root = JarLayout.detect(entries).classRoot;
        Map<String,byte[]> updates = new LinkedHashMap<>();
        int position = 0;
        for (Map.Entry<String,byte[]> entry : entries.entrySet()) {
            progress.update("处理扩展选项", position++, entries.size());
            String path = entry.getKey();
            if (!path.startsWith(root) || !path.endsWith(".class") || path.startsWith(root + "META-INF/")
                    || path.equals(root + "module-info.class")) continue;
            ClassReader reader = new ClassReader(entry.getValue());
            if (!path.equals(root + reader.getClassName() + ".class")) continue;
            ClassNode node = new ClassNode();
            reader.accept(node, ClassReader.EXPAND_FRAMES);
            Unit u = new Unit(node, m -> selector.accepts(node, m), entries, root, updates);
            if (u.methods.isEmpty()) continue;
            if (!ConstantPoolSafety.canRebuild(reader, node))
                throw new IOException("扩展混淆无法安全重建常量池 " + path);
            boolean changed = false;
            String current = "";
            try {
                for (Transform pass : Transform.values()) if (passes.contains(pass)) {
                    current = pass.name();
                    int count = pass.stage.apply(u);
                    if (count != 0) {
                        counts.put(current, counts.get(current) + count);
                        changed = true;
                    }
                }
                if (!changed) continue;
                current = "写回";
                ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(out);
                updates.put(root + node.name + ".class", out.toByteArray());
            } catch (Exception e) {
                throw new IOException(node.name + " / " + current + " 失败 " + e, e);
            }
        }
        position = 0;
        for (Map.Entry<String,byte[]> entry : updates.entrySet()) {
            progress.update("验证字节码", position++, updates.size());
            if (!entry.getKey().endsWith(".class")) continue;
            ClassNode node = new ClassNode();
            new ClassReader(entry.getValue()).accept(node, ClassReader.EXPAND_FRAMES);
            for (MethodNode m : node.methods) {
                if (m.instructions.size() == 0) continue;
                try { new Analyzer<>(new BasicVerifier()).analyze(node.name, m); }
                catch (Exception e) { throw new IOException(node.name + "#" + m.name + m.desc + " 验证失败 " + e, e); }
            }
        }
        entries.putAll(updates);
        return counts;
    }
}
