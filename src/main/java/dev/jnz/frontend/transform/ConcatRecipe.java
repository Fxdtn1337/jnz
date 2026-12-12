package dev.jnz.frontend.transform;

import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** 把 javac 9+ 的常量拼接模板还原成可逐段入池的 Java 8 StringBuilder 指令。 */
final class ConcatRecipe {
    private static final String BUILDER = "java/lang/StringBuilder";
    private static final String STRING = "Ljava/lang/String;";

    static MethodNode expand(Unit u, InvokeDynamicInsnNode site) {
        if (!site.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")
                || !site.bsm.getName().equals("makeConcatWithConstants")
                || site.bsmArgs.length == 0 || !Type.getReturnType(site.desc).equals(Type.getType(String.class))) return null;
        for (Object arg : site.bsmArgs) if (!(arg instanceof String)) return null;
        Type[] types = Type.getArgumentTypes(site.desc);
        String recipe = (String)site.bsmArgs[0];
        if (recipe.chars().filter(c -> c == 1).count() != types.length
                || recipe.chars().filter(c -> c == 2).count() != site.bsmArgs.length - 1
                || recipe.length() == types.length || site.bsmArgs.length > 512) return null;
        MethodNode m = u.helper("concat", site.desc);
        InsnList code = m.instructions;
        code.add(new TypeInsnNode(NEW, BUILDER));
        code.add(new InsnNode(DUP));
        code.add(new MethodInsnNode(INVOKESPECIAL, BUILDER, "<init>", "()V", false));
        int slot = 0, param = 0, constant = 1;
        for (int i = 0; i < recipe.length();) {
            char c = recipe.charAt(i++);
            if (c == 1) {
                Type type = types[param++];
                code.add(new VarInsnNode(type.getOpcode(ILOAD), slot));
                slot += type.getSize();
                switch (type.getSort()) {
                    case Type.BYTE: case Type.SHORT: append(code, "I"); break;
                    case Type.ARRAY: case Type.OBJECT: append(code, "Ljava/lang/Object;"); break;
                    default: append(code, type.getDescriptor());
                }
            } else {
                if (c == 2) code.add(new LdcInsnNode(site.bsmArgs[constant++]));
                else {
                    int start = i - 1;
                    while (i < recipe.length() && recipe.charAt(i) != 1 && recipe.charAt(i) != 2) i++;
                    code.add(new LdcInsnNode(recipe.substring(start, i)));
                }
                append(code, STRING);
            }
        }
        code.add(new MethodInsnNode(INVOKEVIRTUAL, BUILDER, "toString", "()" + STRING, false));
        code.add(new InsnNode(ARETURN));
        return m;
    }

    private static void append(InsnList code, String descriptor) {
        code.add(new MethodInsnNode(INVOKEVIRTUAL, BUILDER, "append", "(" + descriptor + ")L" + BUILDER + ";", false));
    }
}
