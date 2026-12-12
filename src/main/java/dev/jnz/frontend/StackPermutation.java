package dev.jnz.frontend;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** 将 JVM 的槽位宽度转换成 VM 需要复制、跨过的实际值个数。 */
final class StackPermutation implements Opcodes {
    final int top;
    final int below;

    private StackPermutation(int top, int below) {
        this.top = top;
        this.below = below;
    }

    static boolean handles(int op) {
        return op == POP2 || (op >= DUP_X1 && op <= SWAP);
    }

    static StackPermutation decode(int op, Frame<BasicValue> frame) throws Lowering.Unsupported {
        // Analyzer 对控制流不可达的指令返回 null，该位置保留一个 NOP 供标签定位。
        if (frame == null) return new StackPermutation(0, 0);
        if (op == POP2) return new StackPermutation(valuesForSlots(frame, 0, 2), 0);
        if (op == SWAP) return new StackPermutation(1, 1);
        int duplicateSlots = op < DUP2 ? 1 : 2;
        int insertionSlots = (op - DUP) % 3;
        int duplicate = valuesForSlots(frame, 0, duplicateSlots);
        int insert = valuesForSlots(frame, duplicate, insertionSlots);
        return new StackPermutation(duplicate, insert);
    }

    private static int valuesForSlots(Frame<BasicValue> frame, int offset, int slots) throws Lowering.Unsupported {
        int count = 0;
        while (slots > 0) {
            int index = frame.getStackSize() - offset - count - 1;
            if (index < 0) throw new Lowering.Unsupported("stack shuffle underflow");
            slots -= frame.getStack(index).getSize();
            count++;
        }
        if (slots != 0) throw new Lowering.Unsupported("stack shuffle splits category-2 value");
        return count;
    }
}
