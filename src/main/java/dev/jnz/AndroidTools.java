package dev.jnz;

import java.io.IOException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** 外部 DEX、签名工具隔离在独立进程中，保留日志并响应取消。 */
final class AndroidTools {
    final Path root;
    final String java;
    private final Consumer<String> log;

    AndroidTools(Options opt, Consumer<String> log) throws Exception {
        this.log = log;
        if (opt.has("android-tools")) root = opt.path("android-tools");
        else {
            Path jar = Paths.get(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path beside = jar.toAbsolutePath().resolveSibling("tools/android");
            root = Files.isDirectory(beside) ? beside : Paths.get("out/tools/android").toAbsolutePath();
        }
        java = opt.has("android-java") ? opt.path("android-java").toString() : findJava();
    }

    private static String findJava() {
        String override = System.getenv("JNZ_ANDROID_JAVA");
        if (override != null && !override.isEmpty()) return override;
        if (!System.getProperty("java.specification.version").startsWith("1."))
            return Paths.get(System.getProperty("java.home"), "bin", windows() ? "java.exe" : "java").toString();
        if (windows()) {
            Path standard = Paths.get(System.getenv("ProgramFiles"), "Java", "jdk-17", "bin", "java.exe");
            if (Files.isRegularFile(standard)) return standard.toString();
        }
        return Paths.get(System.getProperty("java.home"), "bin", windows() ? "java.exe" : "java").toString();
    }

    private static boolean windows() { return System.getProperty("os.name").startsWith("Windows"); }

    Path required(String name) throws IOException {
        Path path = root.resolve(name);
        if (!Files.isRegularFile(path) || Files.size(path) == 0)
            throw new IOException("缺少 Android 工具 " + path + "，请运行 python scripts/setup_android_tools.py");
        return path;
    }

    void run(Path work, String stage, List<String> args) throws Exception {
        Files.createDirectories(work);
        Path logfile = work.resolve(stage + ".log");
        log.accept("APK " + stage + "，日志 " + logfile);
        Process process = new ProcessBuilder(args).directory(work.toFile()).redirectErrorStream(true)
                .redirectOutput(logfile.toFile()).start();
        int exit;
        try { exit = process.waitFor(); }
        catch (InterruptedException e) { process.destroyForcibly(); throw e; }
        if (exit != 0) throw new IOException("APK " + stage + " 失败（exit " + exit + "）\n"
                + new String(Files.readAllBytes(logfile), StandardCharsets.UTF_8));
    }

    void dexToJar(Path dex, Path jar, Path work, int index) throws Exception {
        Path lib = root.resolve("dex-tools/lib");
        if (!Files.isDirectory(lib)) throw new IOException("缺少 dex2jar 工具 " + lib);
        Path errors = work.resolve("dex-errors-" + index + ".zip");
        run(work, "dex2jar-" + index, Arrays.asList(java, "-cp", lib.toString() + File.separator + "*",
                "com.googlecode.dex2jar.tools.Dex2jarCmd", "--force", "--output", jar.toString(), "--exception-file", errors.toString(), dex.toString()));
        if (Files.exists(errors)) throw new IOException("DEX 转换存在失败方法，未发布 APK。诊断 " + errors);
        if (!Files.isRegularFile(jar)) throw new IOException("DEX 转换未生成 " + jar);
    }

    void dex(Path jar, Path dest, Path work, int api) throws Exception {
        Files.createDirectories(dest);
        run(work, "d8", Arrays.asList(java, "-cp", required("r8.jar").toString(), "com.android.tools.r8.D8",
                "--release", "--min-api", Integer.toString(api), "--output", dest.toString(), jar.toString()));
    }

    Path sign(Path apk, Path work) throws Exception {
        Path signed = work.resolve("signed");
        Files.createDirectories(signed);
        run(work, "sign", Arrays.asList(java, "-jar", required("uber-apk-signer.jar").toString(),
                "--apks", apk.toString(), "--out", signed.toString(), "--allowResign"));
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(signed, "*.apk")) {
            Path result = null;
            for (Path path : paths) {
                if (result != null) throw new IOException("签名器生成多个 APK");
                result = path;
            }
            if (result == null) throw new IOException("签名器未生成 APK");
            run(work, "verify-signature", Arrays.asList(java, "-jar", required("uber-apk-signer.jar").toString(),
                    "--apks", result.toString(), "--onlyVerify"));
            return result;
        }
    }
}
