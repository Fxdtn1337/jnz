package dev.jnz.frontend.transform;

import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

final class Frames {
    private Frames() {}

    static FrameNode at(LabelNode target) {
        for (AbstractInsnNode n = target; n != null && n.getOpcode() < 0; n = n.getNext()) {
            if (!(n instanceof FrameNode)) continue;
            FrameNode frame = (FrameNode)n;
            if (frame.type != F_NEW || frame.local == null || frame.stack == null) return null;
            for (Object v : frame.local) if (v instanceof LabelNode || UNINITIALIZED_THIS.equals(v)) return null;
            return frame;
        }
        return null;
    }
}
