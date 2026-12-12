package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 普通跳转经过不透明谓词，异常跳转经保留栈顶异常对象的中继。 */
final class ControlflowJump extends Stage {
    int apply(Unit u) {
        int count = 0;
        for (MethodNode m : u.methods) {
            if (m.name.startsWith("<") || m.instructions.size() > 8000) continue;
            int budget = 24;
            for (AbstractInsnNode n : m.instructions.toArray()) {
                if (!(n instanceof JumpInsnNode) || n.getOpcode() == JSR) continue;
                JumpInsnNode j = (JumpInsnNode)n;
                FrameNode frame = Frames.at(j.label);
                if (frame == null || !frame.stack.isEmpty()) continue;
                LabelNode relay = new LabelNode();
                InsnList code = m.instructions;
                code.add(relay);
                code.add(new FrameNode(F_NEW, frame.local.size(), frame.local.toArray(), 0, null));
                IntExpression.emit(code, u.random.nextInt(), u.random);
                if (u.random.nextBoolean()) {
                    // n(n+1) 的最低位恒为零。
                    ops(code, DUP, ICONST_1, IADD, IMUL, ICONST_1, IAND);
                } else {
                    // n 和 -n 的最低位相同。
                    ops(code, DUP, INEG, IXOR, ICONST_1, IAND);
                }
                code.add(new JumpInsnNode(IFEQ, j.label));
                ops(code, ACONST_NULL, ATHROW);
                j.label = relay;
                count++;
                if (--budget == 0) break;
            }
            for (TryCatchBlockNode handler : m.tryCatchBlocks) {
                if (budget == 0) break;
                FrameNode frame = Frames.at(handler.handler);
                if (frame == null || frame.stack.size() != 1) continue;
                LabelNode relay = new LabelNode();
                m.instructions.add(relay);
                m.instructions.add(new FrameNode(F_NEW, frame.local.size(), frame.local.toArray(), 1, frame.stack.toArray()));
                IntExpression.emit(m.instructions, u.random.nextInt(), u.random);
                ops(m.instructions, POP);
                m.instructions.add(new JumpInsnNode(GOTO, handler.handler));
                handler.handler = relay;
                budget--;
                count++;
            }
        }
        return count;
    }
}
