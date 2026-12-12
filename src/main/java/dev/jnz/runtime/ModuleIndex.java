package dev.jnz.runtime;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;

/** 固定长模块索引，认证解码后的动态库和存储帧流。 */
final class ModuleIndex {
    final int format;
    final int blocks;
    final long length;
    final byte[] digest;
    final byte[] storedDigest;

    private ModuleIndex(int format, int blocks, long length, byte[] digest, byte[] storedDigest) {
        this.format = format;
        this.blocks = blocks;
        this.length = length;
        this.digest = digest;
        this.storedDigest = storedDigest;
    }

    static ModuleIndex read(String name) throws IOException {
        return decode(name, MetadataCatalog.open(name));
    }

    static ModuleIndex decode(String name, DataInputStream stream) throws IOException {
        try (DataInputStream input = stream) {
            int magic = input.readInt();
            if (magic == ModuleFormat.EXTERNAL_MAGIC || magic == ModuleFormat.DIRECT_MAGIC) {
                long length = input.readLong();
                if (length < 1 || length > ResourceLimits.MODULE_BYTES) throw new IOException("动态库长度超限");
                byte[] hash = new byte[ResourceLimits.DIGEST_BYTES];
                input.readFully(hash);
                BinaryStream.end(input, name);
                return new ModuleIndex(magic, 0, length, hash, null);
            }
            if (magic != ModuleFormat.INDEX_MAGIC) throw new IOException("未知模块索引版本");
            int count = input.readInt();
            long size = input.readLong();
            byte[] digest = new byte[ResourceLimits.DIGEST_BYTES];
            byte[] storedDigest = new byte[ResourceLimits.DIGEST_BYTES];
            input.readFully(digest);
            input.readFully(storedDigest);
            BinaryStream.end(input, name);
            if (count < 1 || count > ResourceLimits.MODULE_BLOCKS || size < count || size > ResourceLimits.MODULE_BYTES
                    || size > (long) count * ModuleFormat.FRAME_BYTES)
                throw new IOException("模块索引损坏");
            return new ModuleIndex(magic, count, size, digest, storedDigest);
        }
    }

    /** 在交给 JVM 前校验实际文件，读取量受索引声明的长度约束。 */
    void verifyFile(Path file) throws IOException {
        String kind = format == ModuleFormat.EXTERNAL_MAGIC ? "外置动态库" : "临时动态库";
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new IOException("找不到" + kind + " " + file, missing);
        }
        if (!attrs.isRegularFile()) throw new IOException(kind + "必须是普通文件 " + file);
        if (attrs.size() != length) throw new IOException(kind + "长度校验失败 " + file);
        MessageDigest actual = DigestCodec.sha256();
        byte[] buffer = new byte[65536];
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            long remaining = length;
            while (remaining > 0) {
                int count = in.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (count < 0) throw new IOException(kind + "读取期间发生截断 " + file);
                actual.update(buffer, 0, count);
                remaining -= count;
            }
            if (in.read() != -1 || !MessageDigest.isEqual(digest, actual.digest()))
                throw new IOException(kind + " SHA-256 或长度校验失败 " + file);
        }
    }
}
