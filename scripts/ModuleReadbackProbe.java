package dev.jnz.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** 独立验证内置模块写完后的文件校验，使用普通数据文件，不加载动态库。 */
public final class ModuleReadbackProbe {
    public static void main(String[] args) throws Exception {
        byte[] bytes = new byte[1024 * 1024];
        ByteArrayOutputStream record = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(record);
        out.writeInt(ModuleFormat.INDEX_MAGIC);
        out.writeInt(1);
        out.writeLong(bytes.length);
        out.write(DigestCodec.hash(bytes));
        out.write(new byte[32]);
        ModuleIndex index = ModuleIndex.decode("probe", new DataInputStream(new ByteArrayInputStream(record.toByteArray())));
        Path file = Files.createTempFile("jnz-readback-", ".dat");
        try {
            Files.write(file, bytes);
            long[] times = new long[21];
            for (int i = -5; i < times.length; i++) {
                long start = System.nanoTime();
                index.verifyFile(file);
                if (i >= 0) times[i] = System.nanoTime() - start;
            }
            Arrays.sort(times);
            System.out.println("median_ns_per_1MiB=" + times[times.length / 2]);
            bytes[bytes.length - 1] ^= 1;
            Files.write(file, bytes);
            try {
                index.verifyFile(file);
                throw new AssertionError("accepted changed staging file");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("临时动态库 SHA-256")) throw expected;
                System.out.println("readback-rejected");
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
