package dev.jnz.protect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import org.objectweb.asm.tree.*;

import static dev.jnz.protect.BytecodePass.*;

/** 成员重排只占用选中方法原来的位置，不改变分派名称、反射参数或字段布局。 */
public final class ClassMask {
    private ClassMask() {}

    public static void apply(ClassNode owner, Predicate<MethodNode> selected, IntSupplier random,
                             Set<BytecodePass> enabled, ProtectionStats stats) {
        if (!enabled.contains(DEBUG) && !enabled.contains(NAMES) && !enabled.contains(METHODS)) return;
        List<Integer> positions = new ArrayList<>();
        boolean whole = !owner.methods.isEmpty();
        for (int i = 0; i < owner.methods.size(); i++) {
            MethodNode method = owner.methods.get(i);
            if (!selected.test(method)) {
                whole = false;
                continue;
            }
            if (enabled.contains(METHODS) && !method.name.startsWith("<")) positions.add(i);
            if (enabled.contains(DEBUG)) {
                for (AbstractInsnNode node : method.instructions.toArray()) {
                    if (node instanceof LineNumberNode) {
                        method.instructions.remove(node);
                        stats.debugEntries++;
                    }
                }
            }
            if (enabled.contains(NAMES) && method.localVariables != null) {
                int index = 0;
                for (LocalVariableNode variable : method.localVariables) {
                    variable.name = "v" + Integer.toUnsignedString(random.getAsInt(), 36) + "_" + index++;
                    stats.localNames++;
                }
            }
        }
        if (whole && enabled.contains(DEBUG)) {
            if (owner.sourceFile != null) stats.debugEntries++;
            if (owner.sourceDebug != null) stats.debugEntries++;
            owner.sourceFile = null;
            owner.sourceDebug = null;
        }
        if (positions.size() > 1) {
            for (int i = positions.size() - 1; i > 0; i--) {
                int j = Math.floorMod(random.getAsInt(), i);
                Collections.swap(owner.methods, positions.get(i), positions.get(j));
            }
            stats.shuffledMethods += positions.size();
        }
    }
}
