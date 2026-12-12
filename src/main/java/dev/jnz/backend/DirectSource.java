package dev.jnz.backend;

import dev.jnz.frontend.Program;
import java.util.List;
import static org.objectweb.asm.Opcodes.IINC;

/** 按基本块生成 Zig，数值字面量和 IINC 增量通过当前方法的数值池读取。 */
final class DirectSource {
    private DirectSource() {}

    static DirectConstants emit(StringBuilder out, Program p) {
        DirectConstants constants = new DirectConstants();
        List<Integer> blocks = BasicBlocks.leaders(p.code);
        out.append("fn d").append(p.id)
           .append("(context: vm.Context, locals: []u64, stack: *vm.Stack) !u64 {\n    var pc: usize = 0;\n    while (true) switch (pc) {\n");
        for (int block = 0; block + 1 < blocks.size(); block++) {
            int start = blocks.get(block), end = blocks.get(block+1);
            out.append("        ").append(start).append(" => {\n            pc = ").append(end).append(";\n");
            for (int i = start; i < end; i++) {
                int j = 3*i;
                int slot = constants.slot(p.code[j], p.code[j+1], p.code[j+2]);
                if (slot >= 0 && p.code[j] != IINC) {
                    out.append("            try stack.pushConstant(").append(slot).append(");\n");
                    continue;
                }
                out.append("            if (try vm.step(context, ").append(p.code[j]).append(", ")
                   .append(Integer.toUnsignedString(p.code[j+1])).append(", ")
                   .append(slot < 0 ? Integer.toUnsignedString(p.code[j+2]) : "@truncate(try stack.constant(" + slot + "))")
                   .append(", locals, stack, &pc)) |value| return value;\n");
            }
            out.append("        },\n");
        }
        out.append("        else => return error.InvalidCode,\n    };\n}\n");
        return constants;
    }
}
