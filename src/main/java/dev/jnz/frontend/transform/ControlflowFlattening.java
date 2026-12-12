package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 兼容帧构成一个分派区，原有异常范围和未初始化对象路径不动。 */
final class ControlflowFlattening extends Stage {
    int apply(Unit u) {
        int count = 0;
        for (MethodNode m : u.methods) {
            if (m.name.startsWith("<") || m.instructions.size() > 6000) continue;
            Map<List<Object>,Island> islands = new LinkedHashMap<>();
            for (AbstractInsnNode n : m.instructions.toArray()) {
                if (n instanceof JumpInsnNode && n.getOpcode() != JSR) {
                    JumpInsnNode j = (JumpInsnNode)n;
                    edge(islands, j.label, target -> j.label = target);
                } else if (n instanceof TableSwitchInsnNode) {
                    TableSwitchInsnNode t = (TableSwitchInsnNode)n;
                    edge(islands, t.dflt, target -> t.dflt = target);
                    cases(islands, t.labels);
                } else if (n instanceof LookupSwitchInsnNode) {
                    LookupSwitchInsnNode l = (LookupSwitchInsnNode)n;
                    edge(islands, l.dflt, target -> l.dflt = target);
                    cases(islands, l.labels);
                }
            }
            int remaining = 96;
            for (Island island : islands.values()) {
                if (island.destinations.size() < 2 || island.destinations.size() > remaining) continue;
                island.emit(m.instructions, u.random);
                count += island.destinations.size();
                remaining -= island.destinations.size();
            }
        }
        return count;
    }

    private void cases(Map<List<Object>,Island> islands, List<LabelNode> targets) {
        for (int i = 0; i < targets.size(); i++) {
            int slot = i;
            edge(islands, targets.get(i), target -> targets.set(slot, target));
        }
    }

    private void edge(Map<List<Object>,Island> islands, LabelNode node, java.util.function.Consumer<LabelNode> patch) {
        FrameNode frame = Frames.at(node);
        if (frame == null || !frame.stack.isEmpty()) return;
        islands.computeIfAbsent(frame.local, Island::new).destinations
                .computeIfAbsent(node, ignored -> new ArrayList<>()).add(patch);
    }

    private static final class Island {
        final Object[] locals;
        final Map<LabelNode,List<java.util.function.Consumer<LabelNode>>> destinations = new LinkedHashMap<>();
        Island(List<Object> types) { locals = types.toArray(); }

        void emit(InsnList code, Random random) {
            LabelNode dispatcher = new LabelNode(), trap = new LabelNode();
            SortedMap<Integer,LabelNode> cases = new TreeMap<>();
            int a = random.nextInt(), b = random.nextInt() | 1, c = random.nextInt();
            List<LabelNode> order = new ArrayList<>(destinations.keySet());
            Collections.shuffle(order, random);
            for (LabelNode target : order) {
                int state;
                do { state = random.nextInt(); } while (cases.putIfAbsent(((state + a) * b) ^ c, target) != null);
                LabelNode route = new LabelNode();
                for (java.util.function.Consumer<LabelNode> patch : destinations.get(target)) patch.accept(route);
                code.add(route);
                code.add(new FrameNode(F_NEW, locals.length, locals, 0, null));
                IntExpression.emit(code, state, random);
                code.add(new JumpInsnNode(GOTO, dispatcher));
            }
            code.add(dispatcher);
            code.add(new FrameNode(F_NEW, locals.length, locals, 1, new Object[]{INTEGER}));
            code.add(new LdcInsnNode(a));
            ops(code, IADD);
            code.add(new LdcInsnNode(b));
            ops(code, IMUL);
            code.add(new LdcInsnNode(c));
            ops(code, IXOR);
            cases.putIfAbsent(random.nextInt(), trap);
            code.add(new LookupSwitchInsnNode(trap, cases.keySet().stream().mapToInt(i -> i).toArray(),
                    cases.values().toArray(new LabelNode[0])));
            code.add(trap);
            code.add(new FrameNode(F_NEW, locals.length, locals, 0, null));
            IntExpression.emit(code, random.nextInt(), random);
            ops(code, POP, ACONST_NULL, ATHROW);
        }
    }
}
