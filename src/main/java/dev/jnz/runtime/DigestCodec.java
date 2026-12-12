package dev.jnz.runtime;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public final class DigestCodec {
    private DigestCodec() {}

    public static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException missing) { throw new AssertionError(missing); }
    }

    public static byte[] hash(byte[] bytes) { return sha256().digest(bytes); }

    /** 定长字段限定名称和内容的边界，后续直接输入解压后的条目字节。 */
    public static void entryHeader(MessageDigest digest, String name, long length) {
        byte[] path = name.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(12).putInt(path.length).putLong(length).array());
        digest.update(path);
    }

    public static byte[] hash(Path file) throws IOException {
        MessageDigest digest = sha256();
        byte[] bytes = new byte[65536];
        try (InputStream in = Files.newInputStream(file)) {
            int length;
            while ((length = in.read(bytes)) != -1) digest.update(bytes, 0, length);
        }
        return digest.digest();
    }

    public static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b & 255) >> 4, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }

    static byte[] unhex(String text) {
        if (text.length() != ResourceLimits.DIGEST_BYTES * 2) throw new IllegalArgumentException("SHA-256 长度错误");
        byte[] result = new byte[ResourceLimits.DIGEST_BYTES];
        for (int i = 0; i < result.length; i++) {
            int a = Character.digit(text.charAt(2 * i), 16), b = Character.digit(text.charAt(2 * i + 1), 16);
            if (a < 0 || b < 0) throw new IllegalArgumentException("SHA-256 格式错误");
            result[i] = (byte) (a * 16 + b);
        }
        return result;
    }
}
