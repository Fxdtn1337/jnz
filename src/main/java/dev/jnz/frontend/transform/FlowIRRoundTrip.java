package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 导出按原物理顺序布局，保留异常范围和调试标签。将密集 switch 转成显式键值边。 */
final class FlowIRRoundTrip extends Stage {
    int apply(Unit u) throws AnalyzerException {
        int rebuilt = 0;
        for (MethodNode m : u.methods) {
            if ((long)m.instructions.size() * (m.maxStack + m.maxLocals) > 1500000) continue;
            FlowGraph graph = new FlowGraph(u.owner.name, m);
            InsnList code = new InsnList();
            // 标签保持对象身份，否则局部变量表、行号和异常表将指向旧方法。
            for (AbstractInsnNode n : graph.nodes) m.instructions.remove(n);
            for (FlowGraph.Block block : graph.blocks) {
                for (int i = block.first; i < block.end; i++) {
                    AbstractInsnNode n = graph.nodes[i];
                    if (n instanceof TableSwitchInsnNode && ((TableSwitchInsnNode)n).labels.size() < 512) {
                        TableSwitchInsnNode t = (TableSwitchInsnNode)n;
                        int[] keys = new int[t.labels.size()];
                        LabelNode[] labels = new LabelNode[keys.length];
                        for (int j = 0; j < keys.length; j++) {
                            keys[j] = t.min + j;
                            labels[j] = (LabelNode)graph.nodes[block.successors.get(j + 1)];
                        }
                        n = new LookupSwitchInsnNode((LabelNode)graph.nodes[block.successors.get(0)], keys, labels);
                    } else if (n instanceof JumpInsnNode) {
                        ((JumpInsnNode)n).label = (LabelNode)graph.nodes[block.successors.get(0)];
                    }
                    // 元数据和无条件边不变，普通指令重新生成，避免引用原指令链。
                    if (n.getOpcode() >= 0 && !(n instanceof JumpInsnNode)
                            && !(n instanceof TableSwitchInsnNode) && !(n instanceof LookupSwitchInsnNode))
                        n = n.clone(null);
                    code.add(n);
                }
            }
            m.instructions = code;
            new Analyzer<>(new BasicVerifier()).analyze(u.owner.name, m);
            rebuilt++;
        }
        return rebuilt;
    }
}
