package dev.jnz.protect;

import dev.jnz.runtime.StringMask;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import org.bouncycastle.crypto.engines.ChaCha7539Engine;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class LiteralMask {
    private LiteralMask() {}

    public static String encode(String text, int seed) {
        byte[] bytes = codeUnits(text);
        StringMask.apply(bytes, seed);
        return Base64.getEncoder().encodeToString(bytes);
    }

    public static String encode(String text, int seed, SecureRandom random, String mode) {
        try {
            switch (mode) {
                case "xor": return encode(text, seed);
                case "aes": return encodeAes(text, seed, random);
                case "chacha20": return stream(text, seed, random, false);
                case "mixed": return stream(text, seed, random, true);
                default: throw new IllegalArgumentException("未知字符串算法 " + mode);
            }
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("无法执行字符串加密 " + mode, error);
        }
    }

    // 混合模式把独立的 AES 密钥、nonce 和认证密文整体交给 ChaCha20，再掩码整个记录。
    private static String stream(String text, int seed, SecureRandom random, boolean mixed)
            throws GeneralSecurityException {
        byte[] payload = mixed ? aesRecord(text, seed, random) : codeUnits(text);
        byte[] packed = new byte[44 + payload.length];
        random.nextBytes(packed);
        try {
            ChaCha7539Engine engine = new ChaCha7539Engine();
            engine.init(true, new ParametersWithIV(new KeyParameter(packed, 12, 32), packed, 0, 12));
            engine.skip(64);
            engine.processBytes(payload, 0, payload.length, packed, 44);
            StringMask.apply(packed, seed);
            return (mixed ? "M:" : "C:") + Base64.getEncoder().encodeToString(packed);
        } finally {
            Arrays.fill(payload, (byte) 0);
            Arrays.fill(packed, (byte) 0);
        }
    }

    public static String encodeAes(String text, int seed, SecureRandom random) throws GeneralSecurityException {
        return "A:" + Base64.getEncoder().encodeToString(aesRecord(text, seed, random));
    }

    private static byte[] aesRecord(String text, int seed, SecureRandom random) throws GeneralSecurityException {
        byte[] key = new byte[16];
        byte[] nonce = new byte[12];
        byte[] clear = codeUnits(text);
        random.nextBytes(key);
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            byte[] ciphertext = cipher.doFinal(clear);
            byte[] packed = new byte[nonce.length + key.length + ciphertext.length];
            System.arraycopy(nonce, 0, packed, 0, nonce.length);
            StringMask.apply(key, seed);
            System.arraycopy(key, 0, packed, nonce.length, key.length);
            System.arraycopy(ciphertext, 0, packed, nonce.length + key.length, ciphertext.length);
            return packed;
        } finally {
            Arrays.fill(key, (byte) 0);
            Arrays.fill(clear, (byte) 0);
        }
    }

    private static byte[] codeUnits(String text) {
        byte[] bytes = new byte[text.length() * 2];
        for (int i = 0; i < text.length(); i++) {
            char unit = text.charAt(i);
            bytes[2 * i] = (byte) (unit >>> 8);
            bytes[2 * i + 1] = (byte) unit;
        }
        return bytes;
    }
}
