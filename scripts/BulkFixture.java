import java.nio.file.*;
import java.util.zip.*;
import org.objectweb.asm.*;
import static org.objectweb.asm.Opcodes.*;

/** 生成跨 60 个包的 12000 方法，包括对各类私有字段的实际 JNI 访问。 */
public final class BulkFixture {
    public static void main(String[] args) throws Exception {
        Path path = Paths.get(args[0]); int classes = Integer.parseInt(args[1]), methods = Integer.parseInt(args[2]);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            put(zip, "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: bulk.Run\r\n\r\n".getBytes("UTF-8"));
            for (int c = 0; c < classes; c++) {
                String owner = "bulk/p" + (c / 2) + "/C" + c;
                ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                out.visit(V1_8, ACC_PUBLIC | ACC_FINAL, owner, null, "java/lang/Object", null);
                out.visitField(ACC_PRIVATE | ACC_STATIC, "seed", "I", null, null).visitEnd();
                MethodVisitor init = out.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
                init.visitCode(); init.visitLdcInsn(c + 1); init.visitFieldInsn(PUTSTATIC, owner, "seed", "I");
                init.visitInsn(RETURN); init.visitMaxs(0, 0); init.visitEnd();
                for (int i = 0; i < methods; i++) {
                    MethodVisitor m = out.visitMethod(ACC_PUBLIC | ACC_STATIC, "m" + i, "(I)I", null, null);
                    m.visitCode(); m.visitVarInsn(ILOAD, 0); m.visitLdcInsn(c * methods + i + 1); m.visitInsn(IMUL);
                    m.visitFieldInsn(GETSTATIC, owner, "seed", "I"); m.visitInsn(IADD); m.visitInsn(IRETURN); m.visitMaxs(0, 0); m.visitEnd();
                }
                MethodVisitor sum = out.visitMethod(ACC_PUBLIC | ACC_STATIC, "sum", "()J", null, null);
                sum.visitCode(); sum.visitInsn(LCONST_0);
                for (int i = 0; i < methods; i++) { sum.visitInsn(ICONST_3); sum.visitMethodInsn(INVOKESTATIC, owner, "m" + i, "(I)I", false); sum.visitInsn(I2L); sum.visitInsn(LADD); }
                sum.visitInsn(LRETURN); sum.visitMaxs(0, 0); sum.visitEnd(); out.visitEnd(); put(zip, owner + ".class", out.toByteArray());
            }
            ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            out.visit(V1_8, ACC_PUBLIC, "bulk/Run", null, "java/lang/Object", null);
            MethodVisitor main = out.visitMethod(ACC_PUBLIC | ACC_STATIC, "main", "([Ljava/lang/String;)V", null, null);
            main.visitCode(); main.visitFieldInsn(GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;"); main.visitInsn(LCONST_0);
            for (int c = 0; c < classes; c++) { main.visitMethodInsn(INVOKESTATIC, "bulk/p" + (c / 2) + "/C" + c, "sum", "()J", false); main.visitInsn(LADD); }
            main.visitMethodInsn(INVOKEVIRTUAL, "java/io/PrintStream", "println", "(J)V", false); main.visitInsn(RETURN); main.visitMaxs(0, 0); main.visitEnd(); out.visitEnd(); put(zip, "bulk/Run.class", out.toByteArray());
        }
        System.out.println("BULK_FIXTURE " + classes * methods + " methods in " + classes + " classes");
    }
    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws Exception { zip.putNextEntry(new ZipEntry(name)); zip.write(bytes); zip.closeEntry(); }
}
