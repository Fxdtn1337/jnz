package dev.jnz;

import dev.jnz.runtime.DigestCodec;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import org.objectweb.asm.tree.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.cert.Certificate;
import java.util.*;

/** 构建时核对签名证书，并在 Application.onCreate 注入校验入口。 */
final class ApkSigning {
    static final String DEBUG_CERT = "1e08a903aef9c3a721510b64ec764d01d3d094eb954161b62544ea8f187b5953";
    private ApkSigning() {}

    static String certificate(AndroidTools tools, Path apk) throws Exception {
        try (URLClassLoader loader = new URLClassLoader(new URL[]{tools.required("uber-apk-signer.jar").toUri().toURL()}, null)) {
            Class<?> builder = loader.loadClass("com.android.apksig.ApkVerifier$Builder");
            Object verifier = builder.getMethod("build").invoke(builder.getConstructor(File.class).newInstance(apk.toFile()));
            Object result = verifier.getClass().getMethod("verify").invoke(verifier);
            if (!Boolean.TRUE.equals(result.getClass().getMethod("isVerified").invoke(result)))
                throw new IOException("APK 签名验证失败");
            List<?> certs = (List<?>) result.getClass().getMethod("getSignerCertificates").invoke(result);
            if (certs.size() != 1) throw new IOException("APK 签名校验当前要求单一当前签名证书");
            return DigestCodec.hex(DigestCodec.hash(((Certificate) certs.get(0)).getEncoded()));
        }
    }

    static String inject(Map<String, byte[]> classes, ApkManifest manifest, Map<String, byte[]> apk, String certificate)
            throws IOException {
        String guard = "jnzapk/G" + UUID.randomUUID().toString().replace("-", "");
        String template = "dev/jnz/android/SignatureGuard";
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        try (InputStream in = ApkSigning.class.getResourceAsStream("/" + template + ".class")) {
            if (in == null) throw new IOException("缺少 Android 签名模板");
            ClassVisitor replace = new ClassRemapper(writer, new SimpleRemapper(template, guard)) {
                @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                    MethodVisitor parent = super.visitMethod(access, name, desc, signature, exceptions);
                    return new MethodVisitor(Opcodes.ASM9, parent) {
                        @Override public void visitLdcInsn(Object value) {
                            super.visitLdcInsn("JN3_ANDROID_CERTIFICATE_SHA256".equals(value) ? certificate : value);
                        }
                    };
                }
            };
            new ClassReader(in).accept(replace, 0);
        }
        classes.put(guard + ".class", writer.toByteArray());
        String application = manifest.applicationName;
        if (application.isEmpty() || application.equals("android.app.Application")) {
            application = "jnzapk.A" + UUID.randomUUID().toString().replace("-", "");
            apk.put("AndroidManifest.xml", ApkXml.application(apk.get("AndroidManifest.xml"), application));
            ClassWriter app = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            String owner = application.replace('.', '/');
            app.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, owner, null, "android/app/Application", null);
            MethodVisitor init = app.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            init.visitCode(); init.visitVarInsn(Opcodes.ALOAD, 0);
            init.visitMethodInsn(Opcodes.INVOKESPECIAL, "android/app/Application", "<init>", "()V", false);
            init.visitInsn(Opcodes.RETURN); init.visitMaxs(0, 0); init.visitEnd();
            onCreate(app, "android/app/Application", guard);
            app.visitEnd(); classes.put(owner + ".class", app.toByteArray());
        } else {
            String owner = application.replace('.', '/');
            byte[] data = classes.get(owner + ".class");
            if (data == null) throw new IOException("找不到 Application 类以注入签名校验 " + application);
            ClassNode app = new ClassNode(); new ClassReader(data).accept(app, 0);
            MethodNode create = null;
            for (MethodNode method : app.methods) if (method.name.equals("onCreate") && method.desc.equals("()V")) create = method;
            if (create == null) {
                ClassNode holder = new ClassNode();
                onCreate(holder, app.superName, guard);
                app.methods.addAll(holder.methods);
            } else {
                if ((create.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) != 0)
                    throw new IOException("Application.onCreate 无可注入的 Java 方法体");
                InsnList check = new InsnList(); check.add(new VarInsnNode(Opcodes.ALOAD, 0));
                check.add(new MethodInsnNode(Opcodes.INVOKESTATIC, guard, "verify", "(Ljava/lang/Object;)V", false));
                create.instructions.insert(check);
            }
            ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS); app.accept(out);
            classes.put(owner + ".class", out.toByteArray());
        }
        return application;
    }

    private static void onCreate(ClassVisitor out, String parent, String guard) {
        MethodVisitor m = out.visitMethod(Opcodes.ACC_PUBLIC, "onCreate", "()V", null, null);
        m.visitCode(); m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKESTATIC, guard, "verify", "(Ljava/lang/Object;)V", false);
        m.visitVarInsn(Opcodes.ALOAD, 0); m.visitMethodInsn(Opcodes.INVOKESPECIAL, parent, "onCreate", "()V", false);
        m.visitInsn(Opcodes.RETURN); m.visitMaxs(1, 1); m.visitEnd();
    }
}
