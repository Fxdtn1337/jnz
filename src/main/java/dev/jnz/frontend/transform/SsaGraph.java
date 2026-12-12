package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * 整数局部变量的块参数 SSA。非整数参数只读，不改变引用类型的合流。
 * 栈上有跨块值、异常边、局部变量类型变化等情况由普通控制流处理器接管。
 */
final class SsaGraph {
    static final class Region {
        final int id;
        final LabelNode label = new LabelNode();
        final int[] input;
        final List<AbstractInsnNode> body = new ArrayList<>();
        int[] output;
        int condition = -1;
        Region taken, next;

        Region(int id, int locals) {
            this.id = id;
            input = new int[locals];
            Arrays.fill(input, -1);
        }
    }

    final List<Region> blocks = new ArrayList<>();
    private int slots;
    private final int originalSlots;

    private SsaGraph(int locals) {
        originalSlots = slots = locals;
    }

    static SsaGraph read(ClassNode owner, MethodNode m) throws AnalyzerException {
        if (m.name.startsWith("<") || !m.tryCatchBlocks.isEmpty() || m.maxLocals > 32
                || m.instructions.size() > 768 || m.visibleLocalVariableAnnotations != null
                || m.invisibleLocalVariableAnnotations != null) return null;
        boolean definition = false;
        for (AbstractInsnNode n : m.instructions) {
            int op = n.getOpcode();
            if (op == ISTORE || op == IINC) definition = true;
            if (op == RET || op == JSR || op == NEW || op == TABLESWITCH || op == LOOKUPSWITCH
                    || op >= LSTORE && op <= ASTORE || op == MONITORENTER || op == MONITOREXIT) return null;
        }
        FlowGraph g = new FlowGraph(owner.name, m);
        if (g.blocks.size() > 64 || !definition && g.blocks.size() < 2) return null;
        SsaGraph result = new SsaGraph(m.maxLocals);
        Map<Integer,Region> regions = new HashMap<>();
        for (FlowGraph.Block b : g.blocks) {
            int first = b.first;
            while (first < b.end && g.nodes[first].getOpcode() < 0) first++;
            if (first == b.end) continue;
            Frame<BasicValue> frame = g.frames[first];
            if (frame == null || frame.getStackSize() != 0) return null;
            Region region = new Region(result.blocks.size(), m.maxLocals);
            result.blocks.add(region);
            regions.put(b.first, region);
            for (int i = 0; i < m.maxLocals; i++)
                if (BasicValue.INT_VALUE.equals(frame.getLocal(i))) region.input[i] = result.slots++;
        }
        if (result.blocks.isEmpty()) return null;
        for (FlowGraph.Block b : g.blocks) {
            Region region = regions.get(b.first);
            if (region == null) continue;
            int[] version = region.input.clone();
            for (int i = b.first; i < b.end; i++) {
                AbstractInsnNode n = g.nodes[i];
                int op = n.getOpcode();
                if (op < 0) continue;
                if (n instanceof JumpInsnNode) {
                    region.taken = regions.get(b.successors.get(0));
                    if (region.taken == null) return null;
                    region.condition = op;
                } else if (op == ILOAD || op == ISTORE || op == IINC) {
                    int slot = op == IINC ? ((IincInsnNode)n).var : ((VarInsnNode)n).var;
                    if (op != ISTORE) {
                        if (version[slot] < 0) return null;
                        region.body.add(new VarInsnNode(ILOAD, version[slot]));
                    }
                    if (op == IINC) {
                        region.body.add(new LdcInsnNode(((IincInsnNode)n).incr));
                        region.body.add(new InsnNode(IADD));
                    }
                    if (op != ILOAD) {
                        version[slot] = result.slots++;
                        region.body.add(new VarInsnNode(ISTORE, version[slot]));
                    }
                } else region.body.add(n.clone(null));
            }
            region.output = version;
            if (b.successors.size() > (region.taken == null ? 0 : 1)) {
                region.next = regions.get(b.end);
                if (region.next == null) return null;
            }
        }
        if (result.slots > 384) return null;
        return result;
    }

    void write(ClassNode owner, MethodNode m, ControlflowFlatteningSSA.Dispatch dispatcher) throws AnalyzerException {
        // 两次导出同一 SSA 图时禁止复用上一次 ClassWriter 已解析的跳转偏移。
        for (Region block : blocks) block.label.resetLabel();
        InsnList code = new InsnList();
        if (dispatcher != null) {
            // 分派循环的每个入口都必须持有一致的验证类型。
            for (int i = originalSlots; i < slots; i++) {
                code.add(new InsnNode(ICONST_0));
                code.add(new VarInsnNode(ISTORE, i));
            }
        }
        int[] initial = new int[originalSlots];
        for (int i = 0; i < initial.length; i++) initial[i] = i;
        transfer(code, initial, blocks.get(0), dispatcher);
        List<Region> layout = new ArrayList<>(blocks);
        if (dispatcher != null) {
            dispatcher.emit(code, blocks);
            Collections.shuffle(layout, dispatcher.random);
        }
        for (Region r : layout) {
            code.add(r.label);
            for (AbstractInsnNode n : r.body) code.add(n.clone(null));
            if (r.condition == GOTO) transfer(code, r.output, r.taken, dispatcher);
            else if (r.taken != null) {
                LabelNode branch = new LabelNode();
                code.add(new JumpInsnNode(r.condition, branch));
                transfer(code, r.output, r.next, dispatcher);
                code.add(branch);
                transfer(code, r.output, r.taken, dispatcher);
            } else if (r.next != null) transfer(code, r.output, r.next, dispatcher);
        }
        // 仅为重建的方法计算帧，避免依赖宿主 ClassLoader 加载应用类。
        MethodNode tmp = new MethodNode(m.access, m.name, m.desc, null, null);
        tmp.instructions = code;
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(owner.version, owner.access, owner.name, null, owner.superName, null);
        tmp.accept(writer);
        writer.visitEnd();
        ClassNode check = new ClassNode();
        new ClassReader(writer.toByteArray()).accept(check, ClassReader.EXPAND_FRAMES);
        MethodNode verified = check.methods.get(0);
        new Analyzer<>(new BasicVerifier()).analyze(owner.name, verified);
        m.instructions = verified.instructions;
        m.maxStack = verified.maxStack;
        m.maxLocals = verified.maxLocals;
        m.localVariables = null;
    }

    private static void transfer(InsnList code, int[] source, Region target, ControlflowFlatteningSSA.Dispatch d) {
        // 先读完再写入，避免循环回边上的并行复制覆盖尚未读取的值。
        for (int i = 0; i < source.length; i++) if (target.input[i] >= 0) {
            if (source[i] < 0) throw new IllegalStateException("SSA 缺少前驱定义 " + i);
            code.add(new VarInsnNode(ILOAD, source[i]));
        }
        for (int i = source.length - 1; i >= 0; i--) if (target.input[i] >= 0)
            code.add(new VarInsnNode(ISTORE, target.input[i]));
        if (d == null) code.add(new JumpInsnNode(GOTO, target.label));
        else d.transfer(code, target.id);
    }
}
