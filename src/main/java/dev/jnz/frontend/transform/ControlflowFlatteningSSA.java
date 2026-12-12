package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 各前驱边先传递 φ 参数，再提交下一个状态。分派器完全替代原直接块间跳转。 */
final class ControlflowFlatteningSSA extends Stage {
    int apply(Unit u) throws AnalyzerException {
        int count = 0;
        for (MethodNode m : u.methods) {
            SsaGraph graph = u.ssa.get(m);
            if (graph == null) graph = SsaGraph.read(u.owner, m);
            if (graph == null || graph.blocks.size() < 3) continue;
            graph.write(u.owner, m, new Dispatch(graph.blocks.size(), u.random));
            count++;
        }
        return count;
    }

    static final class Dispatch {
        final LabelNode loop = new LabelNode();
        final int[] states;
        final int key, factor;
        final Random random;

        Dispatch(int size, Random random) {
            this.random = random;
            states = new int[size];
            factor = random.nextInt() | 3;
            key = random.nextInt();
            Set<Integer> used = new HashSet<>();
            for (int i = 0; i < size; i++)
                do { states[i] = random.nextInt(); } while (!used.add(states[i]));
        }

        void transfer(InsnList code, int destination) {
            code.add(new LdcInsnNode(states[destination] ^ key));
            code.add(new JumpInsnNode(GOTO, loop));
        }

        void emit(InsnList code, List<SsaGraph.Region> regions) {
            code.add(loop);
            code.add(new LdcInsnNode(key));
            ops(code, IXOR);
            code.add(new LdcInsnNode(factor));
            ops(code, IMUL);
            SortedMap<Integer,LabelNode> cases = new TreeMap<>();
            for (SsaGraph.Region region : regions) cases.put(states[region.id] * factor, region.label);
            LabelNode invalid = new LabelNode();
            code.add(new LookupSwitchInsnNode(invalid, cases.keySet().stream().mapToInt(i -> i).toArray(),
                    cases.values().toArray(new LabelNode[0])));
            code.add(invalid);
            ops(code, ACONST_NULL, ATHROW);
        }
    }
}
