package dev.jnz.runtime;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;

final class ModuleTransfer {
    private ModuleTransfer() {}

    static void verifiedCopy(ModuleSource module, Path output) throws IOException {
        try (OutputStream out = Files.newOutputStream(output, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
            verifiedCopy(module, out);
        }
    }

    // 调用方管理输出流。加载器写临时文件，离线核验只计算摘要。
    static void verifiedCopy(ModuleSource module, OutputStream out) throws IOException {
        ModuleIndex index = module.index;
        ModuleBudget budget = new ModuleBudget(index.length);
        MessageDigest digest = DigestCodec.sha256();
        byte[] plainBuffer = new byte[16_384];
        if (index.format == ModuleFormat.DIRECT_MAGIC) {
            try (InputStream in = module.directLibrary()) {
                int count;
                while ((count = in.read(plainBuffer)) != -1) {
                    budget.accept(count);
                    digest.update(plainBuffer, 0, count);
                    out.write(plainBuffer, 0, count);
                }
            }
            if (!budget.complete() || !MessageDigest.isEqual(index.digest, digest.digest()))
                throw new IOException("内置动态库 SHA-256 或长度校验失败 " + module.label());
            return;
        }
        MessageDigest stored = DigestCodec.sha256();
        byte[] compressedBuffer = new byte[16_384];
        for (int part = 0; part < index.blocks; part++) {
            try (InputStream in = module.chunk(part)) {
                DataInputStream framed = new DataInputStream(new DigestInputStream(in, stored));
                ChunkFrame frame = ChunkFrame.read(framed, part);
                budget.accept(frame.decoded);
                frame.decode(framed, out, digest, plainBuffer, compressedBuffer);
            } catch (EOFException truncated) {
                throw new IOException("模块分片截断 " + module.label() + "/" + part, truncated);
            }
        }
        if (!budget.complete() || !MessageDigest.isEqual(index.digest, digest.digest()))
            throw new IOException("模块 SHA-256 或长度校验失败 " + module.label());
        if (!MessageDigest.isEqual(index.storedDigest, stored.digest()))
            throw new IOException("模块存储帧 SHA-256 校验失败 " + module.label());
    }
}
