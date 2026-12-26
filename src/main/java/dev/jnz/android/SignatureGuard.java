package dev.jnz.android;

import java.lang.reflect.Array;
import java.security.MessageDigest;

/** 由 APK 构建器改名并固定签名证书摘要，通过 Android 公共 PackageManager API 校验当前签名。 */
public final class SignatureGuard {
    private SignatureGuard() {}
    public static void verify(Object context) {
        try {
            Class<?> ctx = Class.forName("android.content.Context");
            Object manager = ctx.getMethod("getPackageManager").invoke(context);
            String name = (String) ctx.getMethod("getPackageName").invoke(context);
            Class<?> pm = Class.forName("android.content.pm.PackageManager");
            int sdk = Class.forName("android.os.Build$VERSION").getField("SDK_INT").getInt(null);
            Object info = pm.getMethod("getPackageInfo", String.class, int.class)
                    .invoke(manager, name, sdk >= 28 ? 0x08000000 : 64);
            Object signatures;
            if (sdk >= 28) {
                Object signing = Class.forName("android.content.pm.PackageInfo").getField("signingInfo").get(info);
                signatures = Class.forName("android.content.pm.SigningInfo").getMethod("getApkContentsSigners").invoke(signing);
            } else signatures = Class.forName("android.content.pm.PackageInfo").getField("signatures").get(info);
            int count = signatures == null ? 0 : Array.getLength(signatures);
            if (count != 1) throw new SecurityException("APK signing certificate count mismatch");
            Object signature = Array.get(signatures, 0);
            byte[] certificate = (byte[]) Class.forName("android.content.pm.Signature").getMethod("toByteArray").invoke(signature);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate);
            String expected = "JN3_ANDROID_CERTIFICATE_SHA256";
            if (expected.length() != digest.length * 2) throw new SecurityException("APK signature configuration invalid");
            int diff = 0;
            for (int i = 0; i < digest.length; i++) {
                int value = Character.digit(expected.charAt(i * 2), 16) * 16 + Character.digit(expected.charAt(i * 2 + 1), 16);
                diff |= (digest[i] & 255) ^ value;
            }
            if (diff != 0) throw new SecurityException("APK signing certificate mismatch");
        } catch (SecurityException error) { throw error; }
        catch (Exception error) { throw new SecurityException("Cannot verify APK signing certificate", error); }
    }
}
