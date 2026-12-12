package dev.jnz.frontend.transform;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static org.objectweb.asm.Opcodes.*;

/** 每个整数定义分配一个单独槽位，在前驱边上降低块参数（φ）。 */
final class SSARoundTrip extends Stage {
    int apply(Unit u) throws AnalyzerException {
        int rebuilt = 0;
        for (MethodNode m : u.methods) {
            SsaGraph graph = SsaGraph.read(u.owner, m);
            if (graph == null) continue;
            graph.write(u.owner, m, null);
            u.ssa.put(m, graph);
            rebuilt++;
        }
        return rebuilt;
    }
}
