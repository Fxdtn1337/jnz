import java.net.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.objectweb.asm.*;

/** DEX 不保存 JVM StackMapTable。仅为回归执行重新生成反向转换产物的栈帧。 */
public final class ApkRoundtripFrames {
    public static void main(String[] args) throws Exception {
        Path input = Paths.get(args[0]), output = Paths.get(args[1]);
        try (URLClassLoader loader = new URLClassLoader(new URL[]{input.toUri().toURL()}, ApkRoundtripFrames.class.getClassLoader());
             ZipFile source = new ZipFile(input.toFile());
             ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(output))) {
            Enumeration<? extends ZipEntry> all = source.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = source.getInputStream(entry)) {
                    byte[] buffer = new byte[8192];
                    for (int n; (n = in.read(buffer)) != -1;) bytes.write(buffer, 0, n);
                }
                byte[] data = bytes.toByteArray();
                if (entry.getName().endsWith(".class")) {
                    ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
                        @Override protected ClassLoader getClassLoader() { return loader; }
                    };
                    new ClassReader(data).accept(writer, ClassReader.SKIP_FRAMES);
                    data = writer.toByteArray();
                }
                zip.putNextEntry(new ZipEntry(entry.getName())); zip.write(data); zip.closeEntry();
            }
        }
    }
}
