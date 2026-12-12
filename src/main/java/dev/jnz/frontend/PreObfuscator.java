package dev.jnz.frontend;

import dev.jnz.JarLayout;
import dev.jnz.InspectionProgress;
import dev.jnz.pack.Bundle;
import dev.jnz.protect.BytecodePass;
import dev.jnz.protect.ClassMask;
import dev.jnz.protect.FlowMask;
import dev.jnz.protect.LiteralMask;
import dev.jnz.protect.InstructionMask;
import dev.jnz.protect.ProtectionStats;
import java.security.SecureRandom;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.CodeSizeEvaluator;
import org.objectweb.asm.tree.*;

import static org.objectweb.asm.Opcodes.*;

/** 对选中方法先处理原始 class，再交给 Java→native 前端。 */
public final class PreObfuscator {
    private static final String STRING = "()Ljava/lang/String;";
    private static final String DECODE = "(Ljava/lang/String;I)Ljava/lang/String;";
    private static final String BOOTSTRAP =
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;I)Ljava/lang/invoke/CallSite;";

    public static final class Stats extends ProtectionStats {
        public Map<String,Integer> transforms = java.util.Collections.emptyMap();
    }

    private PreObfuscator() {}

    public static Stats apply(Map<String, byte[]> entries, String includes, String excludes, Bundle.Layout layout) {
        return apply(entries, includes, excludes, layout, "strong", "mixed");
    }

    public static Stats apply(Map<String, byte[]> entries, String includes, String excludes, Bundle.Layout layout,
                              String flowProfile, String cipher) {
        return apply(entries, includes, excludes, layout, flowProfile, cipher, (owner, method) -> false);
    }

    public static Stats apply(Map<String, byte[]> entries, String includes, String excludes, Bundle.Layout layout,
                              String flowProfile, String cipher, BiPredicate<String, MethodNode> nativeLiterals) {
        return apply(entries, includes, excludes, layout, flowProfile, cipher, nativeLiterals, BytecodePass.parse("strong"));
    }

    public static Stats apply(Map<String, byte[]> entries, String includes, String excludes, Bundle.Layout layout,
                              String flowProfile, String cipher, BiPredicate<String, MethodNode> nativeLiterals,
                              Set<BytecodePass> instructions) {
        return apply(entries, includes, excludes, layout, flowProfile, cipher, nativeLiterals, instructions,
                InspectionProgress.NONE);
    }

    public static Stats apply(Map<String, byte[]> entries, String includes, String excludes, Bundle.Layout layout,
                              String flowProfile, String cipher, BiPredicate<String, MethodNode> nativeLiterals,
                              Set<BytecodePass> instructions, InspectionProgress progress) {
        if (!"off".equals(flowProfile) && !"balanced".equals(flowProfile) && !"strong".equals(flowProfile))
            throw new IllegalArgumentException("flow-profile 必须为 off、balanced 或 strong");
        if (!"off".equals(cipher) && !"xor".equals(cipher) && !"aes".equals(cipher)
                && !"chacha20".equals(cipher) && !"mixed".equals(cipher))
            throw new IllegalArgumentException("string-cipher 必须为 off、xor、aes、chacha20 或 mixed");
        Stats total = new Stats();
        if (instructions.isEmpty() && "off".equals(flowProfile) && "off".equals(cipher)) return total;
        SecureRandom random = new SecureRandom();
        MethodSelector selector = new MethodSelector(includes, excludes);
        Handle bsm = new Handle(H_INVOKESTATIC, layout.literalOwner(), layout.literalBootstrap(), BOOTSTRAP, false);
        JarLayout jar = JarLayout.detect(entries);
        int position = 0;
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            progress.update("预处理字节码", position++, entries.size());
            byte[] input = entry.getValue();
            if (!jar.applicationClass(entry.getKey()) || input.length < 8) continue;
            int major = (input[6] & 255) << 8 | input[7] & 255;
            if (major < V1_5 || major > V27) continue;
            try {
                ClassNode node = new ClassNode(ASM9);
                ClassReader reader = new ClassReader(input);
                reader.accept(node, ClassReader.EXPAND_FRAMES);
                if (!ConstantPoolSafety.canRebuild(reader, node)) {
                    total.skippedClasses++;
                    continue;
                }
                Stats stats = rewrite(reader, node, selector, layout, bsm, major, random, flowProfile, cipher, nativeLiterals, instructions);
                if (!stats.changed()) {
                    total.merge(stats);
                    continue;
                }
                ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                entry.setValue(writer.toByteArray());
                total.merge(stats);
            } catch (IllegalStateException error) {
                throw error;
            } catch (RuntimeException skipped) {
                total.skippedClasses++;
                // 前端会用原 class 诊断不可解析项。字节码接近 JVM 大小上限时也保留原 class。
            }
        }
        return total;
    }

    private static Stats rewrite(ClassReader reader, ClassNode owner, MethodSelector selector, Bundle.Layout layout, Handle bsm,
                                 int major, SecureRandom random, String flowProfile, String cipher,
                                 BiPredicate<String, MethodNode> nativeLiterals, Set<BytecodePass> instructions) {
        Stats stats = new Stats();
        ClassNode original = null;
        for (int index = 0; index < owner.methods.size(); index++) {
            MethodNode method = owner.methods.get(index);
            if (!selector.accepts(owner, method)) continue;
            Stats changes = new Stats();
            if ("strong".equals(flowProfile)) changes.sharedReturns = FlowMask.shareReturns(method);
            if (!"off".equals(cipher) && !nativeLiterals.test(owner.name, method))
                rewriteStrings(method, layout, bsm, major, random, cipher, changes);
            InstructionMask.apply(method, random::nextInt, changes, instructions);
            FlowMask.Result flow = FlowMask.apply(method, random::nextInt, flowProfile);
            changes.jumps = flow.edges;
            changes.dispatchers = flow.dispatchers;
            if (!changes.changed()) {
                stats.merge(changes);
                continue;
            }
            CodeSizeEvaluator size = new CodeSizeEvaluator(null);
            method.accept(size);
            if (size.getMaxSize() > 65535) {
                // Keep other methods' transformations when one method risks exceeding Code.code_length.
                if (original == null) {
                    original = new ClassNode(ASM9);
                    reader.accept(original, ClassReader.EXPAND_FRAMES);
                }
                owner.methods.set(index, original.methods.get(index));
                stats.oversizedMethods++;
                continue;
            }
            stats.merge(changes);
        }
        ClassMask.apply(owner, method -> selector.accepts(owner, method), random::nextInt, instructions, stats);
        return stats;
    }

    private static void rewriteStrings(MethodNode method, Bundle.Layout layout, Handle bsm,
                                       int major, SecureRandom random, String cipher, Stats stats) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (!(insn instanceof LdcInsnNode) || !(((LdcInsnNode) insn).cst instanceof String)) continue;
            String text = (String) ((LdcInsnNode) insn).cst;
            if (text.isEmpty()) continue;
            // UTF-16 码元最多 24000 个时，混合记录经 Base64 编码后也小于 CONSTANT_Utf8 上限。
            final int limit = 24000;
            InsnList replacement = new InsnList();
            for (int offset = 0; offset < text.length(); offset += limit) {
                int seed = random.nextInt();
                if (seed == 0) seed = 1;
                String part = text.substring(offset, Math.min(offset + limit, text.length()));
                String mask = LiteralMask.encode(part, seed, random, cipher);
                if (major >= V1_7) {
                    replacement.add(new InvokeDynamicInsnNode("s" + Integer.toUnsignedString(random.nextInt(), 36),
                            STRING, bsm, mask, seed));
                    stats.dynamicSites++;
                } else {
                    replacement.add(new LdcInsnNode(mask));
                    replacement.add(new LdcInsnNode(seed));
                    replacement.add(new MethodInsnNode(INVOKESTATIC, layout.literalOwner(), layout.literalDecode(), DECODE, false));
                }
                if (offset > 0) replacement.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "concat",
                        "(Ljava/lang/String;)Ljava/lang/String;", false));
            }
            if (text.length() > limit) {
                replacement.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "intern", STRING, false));
                stats.splitLiterals++;
            }
            method.instructions.insertBefore(insn, replacement);
            method.instructions.remove(insn);
            stats.literal(cipher);
        }
    }
}
