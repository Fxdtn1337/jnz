package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 按真实指令下标划分基本块，显式记录分支、落空和异常处理器边界。 */
final class FlowGraph {
    static final class Block {
        final int first, end;
        final List<Integer> successors = new ArrayList<>();
        final List<Integer> handlers = new ArrayList<>();

        Block(int first, int end) {
            this.first = first;
            this.end = end;
        }
    }

    final AbstractInsnNode[] nodes;
    final Map<LabelNode,Integer> labels = new IdentityHashMap<>();
    final List<Block> blocks = new ArrayList<>();
    final Frame<BasicValue>[] frames;

    FlowGraph(String owner, MethodNode method) throws AnalyzerException {
        nodes = method.instructions.toArray();
        frames = new Analyzer<>(new BasicInterpreter()).analyze(owner, method);
        SortedSet<Integer> starts = new TreeSet<>();
        starts.add(0);
        for (int i = 0; i < nodes.length; i++)
            if (nodes[i] instanceof LabelNode) labels.put((LabelNode)nodes[i], i);
        for (int i = 0; i < nodes.length; i++) {
            AbstractInsnNode n = nodes[i];
            for (LabelNode target : targets(n)) starts.add(labels.get(target));
            if (terminal(n) || n instanceof JumpInsnNode) starts.add(i + 1);
        }
        for (TryCatchBlockNode handler : method.tryCatchBlocks) {
            starts.add(labels.get(handler.start));
            starts.add(labels.get(handler.end));
            starts.add(labels.get(handler.handler));
        }
        starts.add(nodes.length);
        int previous = 0;
        for (int start : starts) {
            if (start > previous) blocks.add(new Block(previous, start));
            previous = start;
        }
        for (Block block : blocks) {
            AbstractInsnNode last = nodes[block.end - 1];
            for (LabelNode target : targets(last)) block.successors.add(labels.get(target));
            if (!terminal(last) && block.end < nodes.length) block.successors.add(block.end);
            for (TryCatchBlockNode h : method.tryCatchBlocks)
                if (block.first >= labels.get(h.start) && block.first < labels.get(h.end))
                    block.handlers.add(labels.get(h.handler));
        }
    }

    private static boolean terminal(AbstractInsnNode n) {
        int op = n.getOpcode();
        return op == GOTO || op == ATHROW || op == RET || op >= IRETURN && op <= RETURN
                || op == TABLESWITCH || op == LOOKUPSWITCH;
    }

    private static List<LabelNode> targets(AbstractInsnNode n) {
        if (n instanceof JumpInsnNode) return Collections.singletonList(((JumpInsnNode)n).label);
        if (!(n instanceof TableSwitchInsnNode) && !(n instanceof LookupSwitchInsnNode)) return Collections.emptyList();
        List<LabelNode> targets = new ArrayList<>();
        if (n instanceof TableSwitchInsnNode) {
            TableSwitchInsnNode t = (TableSwitchInsnNode)n;
            targets.add(t.dflt);
            targets.addAll(t.labels);
        } else if (n instanceof LookupSwitchInsnNode) {
            LookupSwitchInsnNode l = (LookupSwitchInsnNode)n;
            targets.add(l.dflt);
            targets.addAll(l.labels);
        }
        return targets;
    }
}
