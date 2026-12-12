package dev.jnz.runtime;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** 还原编译器写入的字符串字节，保持 Java UTF-16 码元。 */
public final class StringMask {
    private StringMask() {}

    public static String reveal(String text, int seed) {
        boolean mixed = text.startsWith("M:");
        boolean stream = mixed || text.startsWith("C:");
        boolean aes = text.startsWith("A:");
        byte[] bytes = Base64.getDecoder().decode(stream || aes ? text.substring(2) : text);
        if (!aes) apply(bytes, seed);
        if (stream || aes) {
            byte[] packed = bytes;
            try {
                if (stream) {
                    if (packed.length < 44) throw new IllegalArgumentException("invalid ChaCha20 literal");
                    ChaChaStream.transform(packed);
                }
                bytes = aes || mixed ? decrypt(packed, seed, stream ? 44 : 0)
                        : Arrays.copyOfRange(packed, 44, packed.length);
            } finally {
                Arrays.fill(packed, (byte) 0);
            }
        }
        try {
            if ((bytes.length & 1) != 0) throw new IllegalArgumentException("invalid UTF-16 literal");
            char[] result = new char[bytes.length / 2];
            for (int i = 0; i < result.length; i++) {
                result[i] = (char) ((bytes[2 * i] & 0xff) << 8 | bytes[2 * i + 1] & 0xff);
            }
            return new String(result);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static byte[] decrypt(byte[] packed, int seed, int offset) {
        if (packed.length - offset < 44) throw new IllegalArgumentException("invalid AES literal");
        byte[] key = Arrays.copyOfRange(packed, offset + 12, offset + 28);
        try {
            apply(key, seed);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, packed, offset, 12));
            return cipher.doFinal(packed, offset + 28, packed.length - offset - 28);
        } catch (GeneralSecurityException error) {
            throw new IllegalArgumentException("invalid AES literal", error);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    public static void apply(byte[] bytes, int seed) {
        int word = seed;
        for (int i = 0; i < bytes.length; i++) {
            word ^= word << 13;
            word ^= word >>> 17;
            word ^= word << 5;
            bytes[i] ^= (byte) word;
        }
    }
}
