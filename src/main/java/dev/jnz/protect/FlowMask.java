package dev.jnz.protect;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

import static org.objectweb.asm.Opcodes.*;

public final class FlowMask {
    public static final class Result {
        public final int edges, dispatchers;

        private Result(int edges, int dispatchers) {
            this.edges = edges;
            this.dispatchers = dispatchers;
        }
    }

    private FlowMask() {}

    /** 合并返回点时只传递返回值，公共出口不再读取局部变量。 */
    public static int shareReturns(MethodNode method) {
        if (method.name.startsWith("<") || method.instructions.size() > 16000
                || (long) method.instructions.size() * (method.maxLocals + method.maxStack) > 2000000L)
            return 0;
        Type result = Type.getReturnType(method.desc);
        int opcode = result.getOpcode(IRETURN);
        List<Integer> sites = new ArrayList<>();
        AbstractInsnNode[] nodes = method.instructions.toArray();
        for (int i = 0; i < nodes.length; i++) {
            int op = nodes[i].getOpcode();
            if (op == JSR || op == RET) return 0;
            if (op == opcode) sites.add(i);
        }
        if (sites.size() < 2) return 0;
        Object value;
        switch (result.getSort()) {
            case Type.VOID: value = null; break;
            case Type.FLOAT: value = FLOAT; break;
            case Type.LONG: value = LONG; break;
            case Type.DOUBLE: value = DOUBLE; break;
            case Type.OBJECT: case Type.ARRAY: value = result.getInternalName(); break;
            default: value = INTEGER;
        }
        Object[] stack = value == null ? new Object[0] : new Object[]{value};
        try {
            Frame<BasicValue>[] frames = new Analyzer<>(new BasicInterpreter()).analyze("java/lang/Object", method);
            // JVM 允许 return 下面还有多余的值，不能直接将这些栈合流。
            sites.removeIf(i -> frames[i] == null || frames[i].getStackSize() != stack.length);
        } catch (AnalyzerException unsupported) {
            return 0;
        }
        if (sites.size() < 2) return 0;
        LabelNode exit = new LabelNode();
        for (int i : sites) method.instructions.set(nodes[i], new JumpInsnNode(GOTO, exit));
        method.instructions.add(exit);
        method.instructions.add(new FrameNode(F_NEW, 0, null, stack.length, stack));
        method.instructions.add(new InsnNode(opcode));
        return sites.size();
    }

    public static int apply(MethodNode method, IntSupplier random) {
        return apply(method, random, "balanced").edges;
    }

    public static Result apply(MethodNode method, IntSupplier random, String profile) {
        if (profile.equals("off") || method.name.startsWith("<") || method.instructions.size() > 16000) {
            return new Result(0, 0);
        }
        boolean includeSwitches = profile.equals("strong");
        Map<List<Object>, Region> compatible = new LinkedHashMap<>();
        for (AbstractInsnNode op : method.instructions.toArray()) {
            if (op.getOpcode() == JSR || op.getOpcode() == RET) return new Result(0, 0);
            if (op instanceof JumpInsnNode) {
                JumpInsnNode jump = (JumpInsnNode) op;
                collect(compatible, jump.label, label -> jump.label = label);
            } else if (includeSwitches && op instanceof TableSwitchInsnNode) {
                TableSwitchInsnNode table = (TableSwitchInsnNode) op;
                collect(compatible, table.dflt, label -> table.dflt = label);
                collectCases(compatible, table.labels);
            } else if (includeSwitches && op instanceof LookupSwitchInsnNode) {
                LookupSwitchInsnNode lookup = (LookupSwitchInsnNode) op;
                collect(compatible, lookup.dflt, label -> lookup.dflt = label);
                collectCases(compatible, lookup.labels);
            }
        }
        int edges = 0;
        int dispatchers = 0;
        List<Region> regions = new ArrayList<>(compatible.values());
        Collections.shuffle(regions, new Random(random.getAsInt()));
        for (Region region : regions) {
            if (region.edges.size() >= 2) {
                edges += region.dispatch(method.instructions, random, includeSwitches);
                dispatchers += includeSwitches ? 2 : 1;
            }
        }
        return new Result(edges, dispatchers);
    }

    private static void collectCases(Map<List<Object>, Region> groups, List<LabelNode> labels) {
        for (int i = 0; i < labels.size(); i++) {
            final int index = i;
            collect(groups, labels.get(i), label -> labels.set(index, label));
        }
    }

    private static void collect(Map<List<Object>, Region> groups, LabelNode target, Consumer<LabelNode> edge) {
        FrameNode frame = frameAt(target);
        if (frame == null || frame.type != F_NEW || (frame.stack != null && !frame.stack.isEmpty())) return;
        List<Object> locals = frame.local == null ? Collections.emptyList() : frame.local;
        for (Object value : locals) {
            if (value instanceof LabelNode || UNINITIALIZED_THIS.equals(value)) return;
        }
        groups.computeIfAbsent(locals, Region::new).edges.computeIfAbsent(target, label -> new ArrayList<>()).add(edge);
    }

    private static FrameNode frameAt(LabelNode target) {
        for (AbstractInsnNode node = target; node != null && node.getOpcode() < 0; node = node.getNext()) {
            if (node instanceof FrameNode) return (FrameNode) node;
        }
        return null;
    }

    private static final class Region {
        final Object[] locals;
        final Map<LabelNode, List<Consumer<LabelNode>>> edges = new LinkedHashMap<>();

        private Region(List<Object> locals) {
            this.locals = locals.toArray();
        }

        private int dispatch(InsnList instructions, IntSupplier random, boolean strong) {
            LabelNode dispatcher = new LabelNode();
            int key = random.getAsInt() | 1;
            int factor = strong ? random.getAsInt() | 3 : 1;
            Map<LabelNode, LabelNode> relays = new LinkedHashMap<>();
            int count = 0;
            Map<Integer, LabelNode> cases = new TreeMap<>();
            List<LabelNode> targets = new ArrayList<>(edges.keySet());
            Collections.shuffle(targets, new Random(random.getAsInt()));
            for (LabelNode target : targets) {
                int id = random.getAsInt();
                while (cases.containsKey(id * factor)) id++;
                LabelNode destination = strong ? new LabelNode() : target;
                cases.put(id * factor, destination);
                if (strong) relays.put(destination, target);

                LabelNode stub = new LabelNode();
                for (Consumer<LabelNode> edge : edges.get(target)) {
                    edge.accept(stub);
                    count++;
                }
                instructions.add(stub);
                instructions.add(new FrameNode(F_NEW, locals.length, locals, 0, null));
                instructions.add(new LdcInsnNode(id ^ key));
                instructions.add(new JumpInsnNode(GOTO, dispatcher));
            }
            instructions.add(dispatcher);
            instructions.add(new FrameNode(F_NEW, locals.length, locals, 1, new Object[]{INTEGER}));
            instructions.add(new LdcInsnNode(key));
            instructions.add(new InsnNode(IXOR));
            if (strong) {
                instructions.add(new LdcInsnNode(factor));
                instructions.add(new InsnNode(IMUL));
            }
            emitSwitch(instructions, cases);
            if (strong) {
                // 第一层分派到随机排列的中继，第二层重新编码状态并恢复原跳转目标。
                LabelNode second = new LabelNode();
                int delta = random.getAsInt() | 1;
                cases.clear();
                List<LabelNode> order = new ArrayList<>(relays.keySet());
                Collections.shuffle(order, new Random(random.getAsInt()));
                for (LabelNode relay : order) {
                    int id = random.getAsInt();
                    while (cases.containsKey(id)) id++;
                    cases.put(id, relays.get(relay));
                    instructions.add(relay);
                    instructions.add(new FrameNode(F_NEW, locals.length, locals, 0, null));
                    instructions.add(new LdcInsnNode(id - delta));
                    instructions.add(new JumpInsnNode(GOTO, second));
                }
                instructions.add(second);
                instructions.add(new FrameNode(F_NEW, locals.length, locals, 1, new Object[]{INTEGER}));
                instructions.add(new LdcInsnNode(delta));
                instructions.add(new InsnNode(IADD));
                emitSwitch(instructions, cases);
            }
            return count;
        }

        private void emitSwitch(InsnList instructions, Map<Integer, LabelNode> cases) {
            int[] caseKeys = cases.keySet().stream().mapToInt(Integer::intValue).toArray();
            LabelNode[] caseTargets = cases.values().toArray(new LabelNode[0]);
            instructions.add(new LookupSwitchInsnNode(caseTargets[0], caseKeys, caseTargets));
        }
    }
}
