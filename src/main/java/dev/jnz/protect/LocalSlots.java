package dev.jnz.protect;

import java.util.*;
import java.util.function.IntSupplier;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** 对单槽局部变量做无固定点置换。保留参数、this 和曾经容纳 long/double 的连续槽。 */
final class LocalSlots {
    private LocalSlots() {}

    static int shuffle(MethodNode method, IntSupplier random) {
        int count = method.maxLocals;
        int first = (method.access & ACC_STATIC) == 0 ? 1 : 0;
        for (Type arg : Type.getArgumentTypes(method.desc)) first += arg.getSize();
        if (count - first < 2 || count > 2048) return 0;

        BitSet fixed = new BitSet(count);
        BitSet used = new BitSet(count);
        for (AbstractInsnNode node : method.instructions) {
            int op = node.getOpcode();
            if (op == JSR || op == RET) return 0;
            if (node instanceof VarInsnNode) {
                int slot = ((VarInsnNode) node).var;
                used.set(slot);
                if (op == LLOAD || op == DLOAD || op == LSTORE || op == DSTORE)
                    fixed.set(slot, slot + 2);
            } else if (node instanceof IincInsnNode) {
                used.set(((IincInsnNode) node).var);
            } else if (node instanceof FrameNode) {
                FrameNode frame = (FrameNode) node;
                if (frame.type != F_NEW) return 0;
                int slot = 0;
                if (frame.local != null) for (Object item : frame.local) {
                    if (wide(item)) fixed.set(slot, slot + 2);
                    slot += wide(item) ? 2 : 1;
                }
            }
        }
        if (method.localVariables != null) for (LocalVariableNode local : method.localVariables)
            if ("J".equals(local.desc) || "D".equals(local.desc)) fixed.set(local.index, local.index + 2);
        used.clear(0, first);
        used.andNot(fixed);
        int[] slots = used.stream().toArray();
        if (slots.length < 2) return 0;
        int[] map = new int[count];
        for (int i = 0; i < count; i++) map[i] = i;
        for (int i = slots.length - 1; i > 0; i--) {
            int a = slots[i], b = slots[Math.floorMod(random.getAsInt(), i)];
            int temp = map[a];
            map[a] = map[b];
            map[b] = temp;
        }
        for (AbstractInsnNode node : method.instructions) {
            if (node instanceof VarInsnNode) {
                VarInsnNode var = (VarInsnNode) node;
                var.var = map[var.var];
            } else if (node instanceof IincInsnNode) {
                IincInsnNode inc = (IincInsnNode) node;
                inc.var = map[inc.var];
            } else if (node instanceof FrameNode) {
                remapFrame((FrameNode) node, map);
            }
        }
        if (method.localVariables != null) for (LocalVariableNode local : method.localVariables)
            local.index = map[local.index];
        annotations(method.visibleLocalVariableAnnotations, map);
        annotations(method.invisibleLocalVariableAnnotations, map);
        return slots.length;
    }

    private static boolean wide(Object type) {
        return LONG.equals(type) || DOUBLE.equals(type);
    }

    private static void remapFrame(FrameNode frame, int[] map) {
        if (frame.local == null || frame.local.isEmpty()) return;
        // ASM 的展开帧仍只用一个元素表示双槽值。先展开成物理槽，换位后重新压紧。
        Object[] locals = new Object[map.length];
        Arrays.fill(locals, TOP);
        int pos = 0;
        for (Object value : frame.local) {
            locals[map[pos]] = value;
            pos += wide(value) ? 2 : 1;
        }
        int end = locals.length;
        while (end > 0 && TOP.equals(locals[end - 1])) end--;
        frame.local.clear();
        for (int i = 0; i < end; i++) {
            frame.local.add(locals[i]);
            if (wide(locals[i])) i++;
        }
    }

    private static void annotations(List<LocalVariableAnnotationNode> list, int[] map) {
        if (list != null) for (LocalVariableAnnotationNode annotation : list)
            annotation.index.replaceAll(index -> map[index]);
    }
}
