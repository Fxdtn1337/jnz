package dev.jnz.pack;

import dev.jnz.protect.FlowMask;
import dev.jnz.protect.ClassMask;
import org.objectweb.asm.tree.ClassNode;
import dev.jnz.protect.LiteralMask;
import dev.jnz.protect.InstructionMask;
import org.objectweb.asm.Handle;
import dev.jnz.runtime.DigestCodec;
import java.security.MessageDigest;
import java.util.TreeMap;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.MethodNode;

/** 以新的常量池输出随机命名的运行时实现。 */
final class RuntimeObfuscator {
    static final String BOOTSTRAP = Bundle.RUNTIME + "Bootstrap";
    static final String LITERAL_SITE = Bundle.RUNTIME + "LiteralSite";
    private static final String CODEC = Bundle.RUNTIME + "StringMask";
    private static final String NAMESPACE = Bundle.RUNTIME + "ResourceNamespace";
    private static final String MANIFEST = Bundle.RUNTIME + "ManifestRoot";
    private static final Handle LINK = new Handle(Opcodes.H_INVOKESTATIC, LITERAL_SITE, "link",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "Ljava/lang/String;I)Ljava/lang/invoke/CallSite;", false);
    static final List<String> TEMPLATES = templateNames();

    private RuntimeObfuscator() {}

    private static List<String> templateNames() {
        List<String> templates = new java.util.ArrayList<>(Arrays.asList(
                "Bootstrap", "BindingCache", "PackedResources", "NativeBridge", "PlatformTarget",
                "ModuleIndex", "NativeLibrary", "StringMask", "ChaChaStream", "LiteralSite",
                "ResourceNamespace", "ResourcePaths", "ModuleName", "BinaryStream",
                "DigestCodec", "JarIntegrity", "CatalogRecord", "CatalogReader", "MetadataCatalog",
                "ClassRoute", "GroupRoute", "BridgeNames", "BridgeResolver", "BindingFailure",
                "HostCpu", "HostSystem", "LinuxAbi", "TempWorkspace", "ModuleBudget",
                "ModuleSource", "ModuleTransfer", "ChunkFrame", "DecodedChunk", "ChunkInflater",
                "LoadedGroup", "StagingCleanup", "SymbolicLinks", "ManifestRoot"));
        templates.replaceAll(name -> Bundle.RUNTIME + name);
        return Collections.unmodifiableList(templates);
    }

    static void emit(Map<String, byte[]> entries, Bundle.Layout layout, String catalogDigest, boolean checkJar)
            throws IOException {
        Map<String, String> templates = layout.templates();
        Map<String, ClassReader> classes = new HashMap<>();
        Map<String, String> methods = new HashMap<>();
        Map<String, String> fields = new HashMap<>();
        for (String type : TEMPLATES) {
            ClassReader reader = readTemplate(type);
            classes.put(type, reader);
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public FieldVisitor visitField(int access, String name, String desc,
                                                         String signature, Object value) {
                    fields.put(member(type, name, desc), layout.name('f'));
                    return null;
                }

                @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature,
                                                           String[] exceptions) {
                    if (!name.startsWith("<")) {
                        String mapped;
                        if (type.equals(BOOTSTRAP) && Arrays.asList("bind", "resolve", "execute", "unbox").contains(name))
                            mapped = layout.bootstrapMethod();
                        else if (type.equals(LITERAL_SITE) && name.equals("link")) mapped = layout.literalBootstrap();
                        else if (type.equals(LITERAL_SITE) && name.equals("decode")) mapped = layout.literalDecode();
                        else mapped = layout.name('m');
                        methods.put(member(type, name, desc), mapped);
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        Remapper remap = new Remapper(Opcodes.ASM9) {
            @Override public String map(String internalName) {
                return templates.getOrDefault(internalName, internalName);
            }

            @Override public String mapFieldName(String owner, String name, String descriptor) {
                return fields.getOrDefault(member(owner, name, descriptor), name);
            }

            @Override public String mapMethodName(String owner, String name, String descriptor) {
                return methods.getOrDefault(member(owner, name, descriptor), name);
            }
        };
        for (String original : TEMPLATES) {
            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            ClassVisitor remapper = new ClassRemapper(writer, remap);
            ClassVisitor flow = new FlowVisitor(remapper, layout);
            ClassVisitor output = original.equals(CODEC) || "off".equals(layout.loaderCipher)
                    ? flow : new LiteralVisitor(flow, layout);
            if (original.equals(NAMESPACE) || original.equals(MANIFEST)) {
                // 根摘要所在的类最后生成，避免把摘要自身作为输入。
                String record = original.equals(MANIFEST) && checkJar ? jarRecord(entries) : "";
                output = new BuildConstantsVisitor(output, original, layout, catalogDigest, record);
            }
            ClassNode template = new ClassNode(Opcodes.ASM9);
            classes.get(original).accept(template, ClassReader.EXPAND_FRAMES);
            ClassMask.apply(template, method -> true, layout::seed, layout.loaderPasses, layout.loaderStats);
            template.accept(output);
            Bundle.put(entries, layout.classRoot + templates.get(original) + ".class", writer.toByteArray());
        }
    }

    private static String jarRecord(Map<String, byte[]> entries) {
        MessageDigest digest = DigestCodec.sha256();
        long total = 0;
        for (Map.Entry<String, byte[]> entry : new TreeMap<>(entries).entrySet()) {
            byte[] value = entry.getValue();
            DigestCodec.entryHeader(digest, entry.getKey(), value.length);
            digest.update(value);
            total += value.length;
        }
        return entries.size() + ":" + total + ":" + DigestCodec.hex(digest.digest());
    }

    private static ClassReader readTemplate(String name) throws IOException {
        try (InputStream template = RuntimeObfuscator.class.getResourceAsStream("/" + name + ".class")) {
            if (template == null) throw new IOException("缺少运行时类模板 " + name);
            return new ClassReader(template);
        }
    }

    private static String member(String owner, String name, String desc) {
        return owner + '#' + name + '#' + desc;
    }

    private static final class BuildConstantsVisitor extends ClassVisitor {
        private final String owner, catalogDigest, jarRecord;
        private final Bundle.Layout layout;

        BuildConstantsVisitor(ClassVisitor output, String owner, Bundle.Layout layout, String catalogDigest, String jarRecord) {
            super(Opcodes.ASM9, output);
            this.owner = owner;
            this.layout = layout;
            this.catalogDigest = catalogDigest;
            this.jarRecord = jarRecord;
        }

        @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
            MethodVisitor output = super.visitMethod(access, name, desc, signature, exceptions);
            return new MethodVisitor(Opcodes.ASM9, output) {
                @Override public void visitLdcInsn(Object value) {
                    if (owner.equals(NAMESPACE) && desc.equals("()J") && value instanceof Long) {
                        if (name.equals("left")) value = layout.seedLeft;
                        else if (name.equals("right")) value = layout.seedRight;
                    } else if (owner.equals(MANIFEST) && name.equals("encoded") && "JN3_CATALOG_DIGEST".equals(value)) {
                        value = catalogDigest;
                    } else if (owner.equals(MANIFEST) && name.equals("jarRecord") && "JN3_JAR_RECORD".equals(value)) {
                        value = jarRecord;
                    } else if (owner.equals(MANIFEST) && name.equals("classRoot") && "JN3_CLASS_ROOT".equals(value)) {
                        value = layout.classRoot;
                    }
                    super.visitLdcInsn(value);
                }
            };
        }
    }

    private static final class LiteralVisitor extends ClassVisitor {
        private final Bundle.Layout layout;

        LiteralVisitor(ClassVisitor output, Bundle.Layout layout) {
            super(Opcodes.ASM9, output);
            this.layout = layout;
        }

        @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                                   String[] exceptions) {
            MethodVisitor output = super.visitMethod(access, name, descriptor, signature, exceptions);
            return new MethodVisitor(Opcodes.ASM9, output) {
                @Override public void visitLdcInsn(Object value) {
                    if (!(value instanceof String) || ((String) value).isEmpty()) {
                        super.visitLdcInsn(value);
                        return;
                    }
                    int seed = layout.seed();
                    String masked = LiteralMask.encode((String) value, seed, layout.random, layout.loaderCipher);
                    super.visitInvokeDynamicInsn(layout.name('s'), "()Ljava/lang/String;", LINK, masked, seed);
                    layout.loaderStats.literal(layout.loaderCipher);
                    layout.loaderStats.dynamicSites++;
                }
            };
        }
    }

    private static final class FlowVisitor extends ClassVisitor {
        private final Bundle.Layout layout;

        FlowVisitor(ClassVisitor output, Bundle.Layout layout) {
            super(Opcodes.ASM9, output);
            this.layout = layout;
        }

        @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                                   String[] exceptions) {
            MethodVisitor target = super.visitMethod(access, name, descriptor, signature, exceptions);
            return new MethodNode(Opcodes.ASM9, access, name, descriptor, signature, exceptions) {
                @Override public void visitEnd() {
                    if ("strong".equals(layout.loaderFlow)) layout.loaderStats.sharedReturns += FlowMask.shareReturns(this);
                    InstructionMask.apply(this, layout::seed, layout.loaderStats, layout.loaderPasses);
                    FlowMask.Result flow = FlowMask.apply(this, layout::seed, layout.loaderFlow);
                    layout.loaderStats.jumps += flow.edges;
                    layout.loaderStats.dispatchers += flow.dispatchers;
                    accept(target);
                }
            };
        }
    }
}
