package dev.jnz.protect;

import java.util.List;
import java.util.Set;
import static dev.jnz.protect.BytecodePass.*;
import java.util.TreeMap;
import java.util.function.IntSupplier;
import org.objectweb.asm.tree.*;

import static org.objectweb.asm.Opcodes.*;

/** 每次替换保持原指令的出入栈类型，浮点常量使用标准库按原始位模式还原。 */
public final class InstructionMask {
    private InstructionMask() {}

    public static void apply(MethodNode method, IntSupplier random, ProtectionStats stats, Set<BytecodePass> enabled) {
        if (enabled.isEmpty()) return;
        if (enabled.contains(LOCALS)) stats.localSlots += LocalSlots.shuffle(method, random);
        InsnList code = method.instructions;
        // 对快照做一次改写，避免递归处理新生成的常量和算术指令。
        for (AbstractInsnNode node : code.toArray()) {
            int op = node.getOpcode();
            if (op < 0) continue;
            InsnList out = new InsnList();
            Object value = node instanceof LdcInsnNode ? ((LdcInsnNode) node).cst : null;
            if (op >= ICONST_M1 && op <= ICONST_5) value = op - ICONST_0;
            if (op == BIPUSH || op == SIPUSH) value = ((IntInsnNode) node).operand;
            if (op == LCONST_0 || op == LCONST_1) value = (long) (op - LCONST_0);
            if (op >= FCONST_0 && op <= FCONST_2) value = (float) (op - FCONST_0);
            if (op == DCONST_0 || op == DCONST_1) value = (double) (op - DCONST_0);
            if (enabled.contains(FLOATS) && value instanceof Float) {
                number(out, Float.floatToRawIntBits((Float) value), random);
                out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Float", "intBitsToFloat", "(I)F", false));
                stats.floats++;
            } else if (enabled.contains(FLOATS) && value instanceof Double) {
                number(out, Double.doubleToRawLongBits((Double) value), random);
                out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Double", "longBitsToDouble", "(J)D", false));
                stats.floats++;
            } else if (enabled.contains(NUMBERS) && (value instanceof Integer || value instanceof Long)) {
                number(out, (Number) value, random);
                stats.numbers++;
            } else if (enabled.contains(INCREMENTS) && op == IINC) {
                IincInsnNode inc = (IincInsnNode) node;
                out.add(new VarInsnNode(ILOAD, inc.var));
                int delta = random.getAsInt() | 1;
                out.add(new LdcInsnNode(delta));
                out.add(new InsnNode(ISUB));
                out.add(new LdcInsnNode(delta + inc.incr));
                out.add(new InsnNode(IADD));
                out.add(new VarInsnNode(ISTORE, inc.var));
                stats.increments++;
            } else if (enabled.contains(ARITHMETIC) && (op == IADD || op == ISUB)) {
                // x+y = (x|y)+(x&y) = (x^y)+2*(x&y)，溢出按 32 位模运算。
                if (op == ISUB) out.add(new InsnNode(INEG));
                boolean twice = random.getAsInt() < 0;
                ops(out, DUP2, twice ? IXOR : IOR, DUP_X2, POP, IAND);
                if (twice) ops(out, DUP, IADD);
                out.add(new InsnNode(IADD));
                stats.arithmetic++;
            } else if (enabled.contains(BITWISE) && (op == IXOR || op == IOR || op == IAND)) {
                if (op == IXOR) ops(out, DUP2, IOR, DUP_X2, POP, IAND, ISUB);
                else ops(out, ICONST_M1, IXOR, SWAP, ICONST_M1, IXOR,
                        op == IOR ? IAND : IOR, ICONST_M1, IXOR);
                stats.bitwise++;
            } else if (enabled.contains(COMPARISONS) && op >= IFEQ && op <= IF_ICMPLE) {
                comparison(out, (JumpInsnNode) node, random);
                stats.comparisons++;
            } else if (enabled.contains(SWITCHES) && (op == TABLESWITCH || op == LOOKUPSWITCH)) {
                remapSwitch(out, node, random);
                stats.switches++;
            } else continue;
            code.insertBefore(node, out);
            code.remove(node);
        }
    }

    private static void number(InsnList out, Number value, IntSupplier random) {
        boolean subtract = random.getAsInt() < 0;
        if (value instanceof Long) {
            long key = wide(random) | 1L, delta = wide(random) | 1L;
            out.add(new LdcInsnNode((value.longValue() + (subtract ? delta : -delta)) ^ key));
            out.add(new LdcInsnNode(key));
            out.add(new InsnNode(LXOR));
            out.add(new LdcInsnNode(delta));
            out.add(new InsnNode(subtract ? LSUB : LADD));
        } else {
            int key = random.getAsInt() | 1, delta = random.getAsInt() | 1;
            out.add(new LdcInsnNode((value.intValue() + (subtract ? delta : -delta)) ^ key));
            out.add(new LdcInsnNode(key));
            out.add(new InsnNode(IXOR));
            out.add(new LdcInsnNode(delta));
            out.add(new InsnNode(subtract ? ISUB : IADD));
        }
    }

    private static long wide(IntSupplier random) {
        return ((long) random.getAsInt() << 32) | (random.getAsInt() & 0xffffffffL);
    }

    private static void comparison(InsnList out, JumpInsnNode jump, IntSupplier random) {
        int op = jump.getOpcode();
        boolean pair = op >= IF_ICMPEQ;
        int test = pair ? op : op + IF_ICMPEQ - IFEQ;
        if (test == IF_ICMPEQ || test == IF_ICMPNE) {
            if (pair) out.add(new InsnNode(IXOR));
            // 奇数乘法是模 2^32 上的双射，只有零能映射到 salt。
            int salt = random.getAsInt() | 1;
            out.add(new LdcInsnNode(random.getAsInt() | 3));
            out.add(new InsnNode(IMUL));
            out.add(new LdcInsnNode(salt));
            out.add(new InsnNode(IXOR));
            out.add(new LdcInsnNode(salt));
        } else {
            // ~x = -1-x 在整个有符号整数区间严格递减，避免减法比较的溢出。
            if (!pair) out.add(new InsnNode(ICONST_0));
            ops(out, ICONST_M1, IXOR, SWAP, ICONST_M1, IXOR);
        }
        out.add(new JumpInsnNode(test, jump.label));
    }

    private static void remapSwitch(InsnList out, AbstractInsnNode node, IntSupplier random) {
        TableSwitchInsnNode table = node instanceof TableSwitchInsnNode ? (TableSwitchInsnNode) node : null;
        LookupSwitchInsnNode lookup = table == null ? (LookupSwitchInsnNode) node : null;
        List<LabelNode> targets = table == null ? lookup.labels : table.labels;
        int factor = random.getAsInt() | 3, salt = random.getAsInt() | 1;
        TreeMap<Integer, LabelNode> map = new TreeMap<>();
        for (int i = 0; i < targets.size(); i++) {
            int key = table == null ? lookup.keys.get(i) : table.min + i;
            map.put((key * factor) ^ salt, targets.get(i));
        }
        out.add(new LdcInsnNode(factor));
        out.add(new InsnNode(IMUL));
        out.add(new LdcInsnNode(salt));
        out.add(new InsnNode(IXOR));
        out.add(new LookupSwitchInsnNode(table == null ? lookup.dflt : table.dflt,
                map.keySet().stream().mapToInt(Integer::intValue).toArray(),
                map.values().toArray(new LabelNode[0])));
    }

    private static void ops(InsnList output, int... codes) {
        for (int code : codes) output.add(new InsnNode(code));
    }
}
