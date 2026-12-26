package dev.jnz;

import android.app.Application;
import android.content.pm.PackageManager;
import android.os.Build;
import dev.jnz.runtime.DigestCodec;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** 在可控 Android API 桩上执行实际注入的 Application，覆盖正确证书和拒绝路径。 */
public final class ApkProtectionProbe {
    static final class AppLoader extends ClassLoader {
        final Map<String, byte[]> classes;
        AppLoader(Map<String, byte[]> classes) { super(ApkProtectionProbe.class.getClassLoader()); this.classes = classes; }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!classes.containsKey(name.replace('.', '/') + ".class")) return super.loadClass(name, resolve);
            Class<?> type = findLoadedClass(name);
            if (type == null) { byte[] data = classes.get(name.replace('.', '/') + ".class"); type = defineClass(name, data, 0, data.length); }
            if (resolve) resolveClass(type);
            return type;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 3) { packaged(args); return; }
        byte[] manifest;
        try (ZipFile zip = new ZipFile(args[0]); InputStream in = zip.getInputStream(zip.getEntry("AndroidManifest.xml"))) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[4096];
            for (int count; (count = in.read(buffer)) != -1;) bytes.write(buffer, 0, count);
            manifest = bytes.toByteArray();
        }
        for (String custom : Arrays.asList("", "androidtest.CustomApp", "androidtest.EmptyApp")) {
            for (int sdk : new int[]{26, 28, 35}) {
                Map<String, byte[]> apk = new HashMap<>(); apk.put("AndroidManifest.xml", manifest);
                ApkManifest info = ApkManifest.read(manifest); info.applicationName = custom;
                Map<String, byte[]> classes = new HashMap<>();
                if (!custom.isEmpty()) classes.put(custom.replace('.', '/') + ".class", Files.readAllBytes(Paths.get(args[1], custom.replace('.', '/') + ".class")));
                byte[] cert = "test-signature-certificate".getBytes("UTF-8");
                String app = ApkSigning.inject(classes, info, apk, DigestCodec.hex(DigestCodec.hash(cert)));
                if (custom.isEmpty() && !ApkManifest.read(apk.get("AndroidManifest.xml")).applicationName.equals(app))
                    throw new AssertionError("Application manifest injection failed");
                AppLoader loader = new AppLoader(classes);
                Object instance = loader.loadClass(app).getConstructor().newInstance();
                Method onCreate = instance.getClass().getMethod("onCreate");
                Build.VERSION.SDK_INT = sdk; PackageManager.CERTIFICATE = cert; PackageManager.COUNT = 1;
                Application.calls = 0; onCreate.invoke(instance);
                if (Application.calls != 1 || PackageManager.lastFlags != (sdk >= 28 ? 0x08000000 : 64))
                    throw new AssertionError("Correct certificate or lifecycle forwarding failed");
                PackageManager.CERTIFICATE = "different-signer".getBytes("UTF-8");
                rejected(onCreate, instance);
                PackageManager.CERTIFICATE = cert; PackageManager.COUNT = 2; rejected(onCreate, instance);
                PackageManager.COUNT = 0; rejected(onCreate, instance);
                if (Application.calls != 1) throw new AssertionError("Rejected signer reached application body");
            }
        }
        System.out.println("APK_SIGNATURE_OK correct/wrong/multiple/missing signer on API 26/28/35 and default/custom Application");
    }

    private static void packaged(String[] args) throws Exception {
        Map<String, byte[]> classes = new HashMap<>();
        try (ZipFile zip = new ZipFile(args[1])) {
            Enumeration<? extends ZipEntry> all = zip.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                if (!entry.getName().endsWith(".class")) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
                    for (int count; (count = in.read(buffer)) != -1;) bytes.write(buffer, 0, count);
                    classes.put(entry.getName(), bytes.toByteArray());
                }
            }
        }
        ApkManifest manifest;
        try (ZipFile zip = new ZipFile(args[0]); InputStream in = zip.getInputStream(zip.getEntry("AndroidManifest.xml"))) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
            for (int count; (count = in.read(buffer)) != -1;) bytes.write(buffer, 0, count);
            manifest = ApkManifest.read(bytes.toByteArray());
        }
        byte[] certificate;
        try (java.net.URLClassLoader verifier = new java.net.URLClassLoader(new java.net.URL[]{Paths.get(args[2]).toUri().toURL()}, null)) {
            Class<?> builder = verifier.loadClass("com.android.apksig.ApkVerifier$Builder");
            Object check = builder.getMethod("build").invoke(builder.getConstructor(File.class).newInstance(new File(args[0])));
            Object result = check.getClass().getMethod("verify").invoke(check);
            List<?> certs = (List<?>) result.getClass().getMethod("getSignerCertificates").invoke(result);
            certificate = ((java.security.cert.Certificate) certs.get(0)).getEncoded();
        }
        Object app = new AppLoader(classes).loadClass(manifest.applicationName).getConstructor().newInstance();
        Method method = app.getClass().getMethod("onCreate");
        for (int sdk : new int[]{26, 28, 35}) {
            Build.VERSION.SDK_INT = sdk; PackageManager.CERTIFICATE = certificate; PackageManager.COUNT = 1;
            Application.calls = 0; method.invoke(app);
            if (Application.calls != 1) throw new AssertionError("Packaged Application lifecycle failed");
            PackageManager.CERTIFICATE = "wrong-packaged-signer".getBytes("UTF-8"); rejected(method, app);
            if (Application.calls != 1) throw new AssertionError("Packaged wrong signer was accepted");
        }
        System.out.println("APK_PACKAGED_SIGNATURE_OK obfuscated DEX roundtrip accepts correct certificate and rejects another signer");
    }

    private static void rejected(Method method, Object receiver) throws Exception {
        try { method.invoke(receiver); throw new AssertionError("Untrusted signer accepted"); }
        catch (InvocationTargetException error) { if (!(error.getCause() instanceof SecurityException)) throw error; }
    }
}
