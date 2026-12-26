package dev.jnz;

import dev.jnz.runtime.PlatformTarget;
import dev.jnz.runtime.DigestCodec;
import dev.jnz.frontend.transform.Transform;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.*;

/** APK 的 DEX 转换、原生 ABI 选择和资源保真重打包入口。 */
final class ApkPipeline {
    private ApkPipeline() {}

    static boolean accepts(Path input) throws IOException {
        if (input.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".apk")) return true;
        if (!Files.isRegularFile(input)) return false;
        try (ZipFile zip = new ZipFile(input.toFile())) {
            return zip.getEntry("AndroidManifest.xml") != null && zip.getEntry("classes.dex") != null;
        }
    }

    static void execute(Options opt, Consumer<String> log, Main.InspectionListener listener) throws Exception {
        Path input = opt.path("input");
        boolean inspect = opt.command.equals("inspect");
        boolean bytecode = opt.command.equals("obfuscate") || opt.get("apk-mode", "both").equals("bytecode");
        if (opt.command.equals("emit-rust")) throw new IOException("APK 请使用 inspect、build 或 obfuscate");
        Path output = inspect ? null : opt.path("output");
        Path report = opt.has("report") ? opt.path("report")
                : (inspect ? input : output).resolveSibling((inspect ? input : output).getFileName() + ".reports/apk.json");
        if (output != null && (same(input, output) || same(report, output)) || same(input, report))
            throw new IOException("APK 输入、输出和报告需要使用不同文件");
        Path parent = opt.has("work-dir") ? opt.path("work-dir")
                : (inspect ? report.getParent() : output.resolveSibling(output.getFileName() + ".build"));
        Files.createDirectories(parent);
        Path work = Files.createTempDirectory(parent, "apk-").toAbsolutePath();
        log.accept("识别到 APK，工作目录 " + work);
        Archive archive = Archive.read(input, false, listener::progress);
        Map<String, byte[]> entries = archive.entries;
        for (String name : entries.keySet()) if (name.startsWith("assets/META-INF/jnz/"))
            throw new IOException("输入 APK 已包含 J2Rust native 运行时，请使用未处理的原包");
        ApkManifest manifest = ApkManifest.read(entries.get("AndroidManifest.xml"));
        List<String> dexNames = new ArrayList<>();
        Set<String> detected = new LinkedHashSet<>();
        for (String name : entries.keySet()) {
            if (name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")) dexNames.add(name);
            if (name.startsWith("lib/") && name.endsWith(".so")) {
                String[] fields = name.split("/", -1);
                if (fields.length != 3) continue;
                String target = abiTarget(fields[1]);
                if (target == null) throw new IOException("APK 包含暂不支持的 ABI " + fields[1]);
                verifyElf(entries.get(name), target, name);
                detected.add(target);
            }
        }
        if (!dexNames.contains("classes.dex")) throw new IOException("APK 缺少 classes.dex，资源拆分 APK 需要先与主包合并");
        dexNames.sort(Comparator.comparingInt(ApkPipeline::dexNumber));
        Set<String> targets = targets(opt, detected);
        int api = Integer.parseInt(opt.get("android-api", Integer.toString(manifest.minSdk)));
        if (!bytecode && !inspect && manifest.minSdk < 26)
            throw new IOException("APK native 运行时需要 minSdkVersion >= 26，当前为 " + manifest.minSdk + "。可使用 --apk-mode bytecode");
        if (api > manifest.minSdk) throw new IOException("android-api 不能高于 APK 的 minSdkVersion " + manifest.minSdk);
        log.accept("APK " + manifest.packageName + "，minSdk " + manifest.minSdk + "，DEX " + dexNames.size()
                + " 个，Android 目标 " + targets);
        AndroidTools tools = new AndroidTools(opt, log);
        tools.required("r8.jar");
        Map<String, byte[]> classes = new LinkedHashMap<>();
        for (int n = 0; n < dexNames.size(); n++) {
            String name = dexNames.get(n);
            listener.progress("转换 DEX", n, dexNames.size());
            Path dex = work.resolve(name), jar = work.resolve("dex-" + n + ".jar");
            Files.write(dex, entries.get(name));
            tools.dexToJar(dex, jar, work, n);
            Archive converted = Archive.read(jar, false, InspectionProgress.NONE);
            for (Map.Entry<String, byte[]> item : converted.entries.entrySet()) if (item.getKey().endsWith(".class")) {
                if (classes.putIfAbsent(item.getKey(), item.getValue()) != null)
                    throw new IOException("APK 的多个 DEX 包含重复类 " + item.getKey());
            }
        }
        int originalClasses = classes.size();
        if (originalClasses == 0) throw new IOException("DEX 转换没有生成类");
        Map<String, String> resources = !inspect && opt.get("apk-resources", "rename").equals("rename")
                ? ApkResources.rename(entries, archive.storedEntries) : Collections.emptyMap();
        if (!resources.isEmpty()) AndroidClassAdapter.resourcePaths(classes, resources);
        String expectedCertificate = null;
        String signatureApplication = null;
        if (!inspect && opt.get("apk-signature-check", "signer").equals("signer")) {
            if (opt.get("apk-sign", "debug").equals("debug")) expectedCertificate = ApkSigning.DEBUG_CERT;
            else if (opt.has("apk-cert-sha256")) expectedCertificate = opt.get("apk-cert-sha256", "").toLowerCase(Locale.ROOT);
            else throw new IOException("未签名 APK 启用签名校验时需要 --apk-cert-sha256 指定最终签名证书摘要");
            signatureApplication = ApkSigning.inject(classes, manifest, entries, expectedCertificate);
            log.accept("APK 签名校验已注入 Application " + signatureApplication);
        }
        Path classJar = work.resolve("application.jar");
        writeClasses(classJar, classes);
        Path translated = work.resolve("translated.jar"), innerReport = work.resolve("frontend.json");
        List<String> command = new ArrayList<>();
        command.add(inspect ? "inspect" : bytecode ? "obfuscate" : "build");
        option(command, "input", classJar.toString());
        if (!inspect) option(command, "output", translated.toString());
        option(command, "report", innerReport.toString());
        for (String key : Arrays.asList("include", "exclude", "strict", "java-bridges", "transforms", "pre-obfuscation",
                "flow-profile", "bytecode-profile", "string-cipher", "vm-coverage", "vm-include", "module-size", "module-methods", "module-scope", "jni-bridges",
                "loader-bytecode-profile", "loader-flow-profile", "loader-string-cipher", "rustc", "zig", "native-backend", "android-ndk")) {
            if (bytecode && !Arrays.asList("include", "exclude", "transforms").contains(key)) continue;
            if (opt.has(key)) option(command, key, opt.get(key, ""));
        }
        if (!bytecode && expectedCertificate != null) {
            removeOption(command, "exclude");
            option(command, "exclude", opt.get("exclude", "") + (opt.get("exclude", "").isEmpty() ? "" : ",") + "jnzapk/*");
        }
        if (bytecode && !opt.has("transforms")) option(command, "transforms", "all");
        if (!bytecode && !inspect) {
            option(command, "targets", String.join(",", targets));
            option(command, "android-api", Integer.toString(api));
            option(command, "native-output", "direct");
            option(command, "integrity", "module");
            if (!opt.has("native-backend")) option(command, "native-backend", "zig");
            // DEX 不支持 JVM 自定义字符串引导方法。字符串数组加密使用普通静态调用。
            if (!opt.has("string-cipher")) option(command, "string-cipher", "off");
            if (!opt.has("loader-string-cipher")) option(command, "loader-string-cipher", "off");
            if (opt.get("apk-mode", "both").equals("native")) {
                removeOption(command, "pre-obfuscation");
                option(command, "pre-obfuscation", "off");
            } else if (!opt.has("transforms")) option(command, "transforms", "StringArrayedEncrypt");
        }
        if (inspect) {
            // inspect 不使用构建专用参数。
            Set<String> allowed = BuildConfig.optionsFor("inspect");
            command.removeIf(value -> value.startsWith("--") && !allowed.contains(value.substring(2, value.indexOf('='))));
        }
        Main.execute(command.toArray(new String[0]), log, new Main.InspectionListener() {
            @Override public void inspected(int methods, int initializers, int skipped) { listener.inspected(methods, initializers, skipped); }
            @Override public void progress(String stage, int position, int total) { listener.progress(stage, position, total); }
        });
        byte[] frontend = Files.readAllBytes(innerReport);
        if (inspect) {
            listener.beforeReport();
            publishReport(report, metadata(manifest, targets, dexNames.size(), originalClasses, false, frontend, null));
            listener.reportPublished(report);
            log.accept("APK 检查报告 " + report);
            return;
        }
        Archive protectedJar = Archive.read(translated, false, InspectionProgress.NONE);
        AndroidClassAdapter.adapt(protectedJar.entries);
        Path adapted = work.resolve("android-classes.jar");
        protectedJar.writeJar(adapted);
        Path dexOutput = work.resolve("dex-output");
        tools.dex(adapted, dexOutput, work, manifest.minSdk);
        for (String name : dexNames) entries.remove(name);
        entries.keySet().removeIf(ApkPipeline::signature);
        int newDex = 0;
        try (DirectoryStream<Path> dex = Files.newDirectoryStream(dexOutput, "classes*.dex")) {
            for (Path path : dex) {
                byte[] data = Files.readAllBytes(path);
                if (data.length < 112 || data[0] != 'd' || data[1] != 'e' || data[2] != 'x')
                    throw new IOException("D8 输出的 DEX 无效 " + path);
                entries.put(path.getFileName().toString(), data);
                newDex++;
            }
        }
        if (newDex == 0) throw new IOException("D8 未生成 DEX");
        if (manifest.minSdk < 21 && newDex > 1) throw new IOException("低于 API 21 的多 DEX APK 需要主 DEX 列表");
        for (Map.Entry<String, byte[]> item : protectedJar.entries.entrySet()) {
            String name = item.getKey();
            if (name.endsWith(".class") || name.equals("META-INF/MANIFEST.MF")) continue;
            String dest = name.startsWith("META-INF/jnz/") ? "assets/" + name : name;
            byte[] old = entries.putIfAbsent(dest, item.getValue());
            if (old != null && !Arrays.equals(old, item.getValue())) throw new IOException("APK 资源冲突 " + dest);
            if (name.startsWith("META-INF/jnz/") && name.endsWith("/module.so")) {
                String target = null;
                for (String candidate : targets) if (name.contains("/" + candidate + "/")) target = candidate;
                if (target == null) throw new IOException("无法识别 Android native 模块 ABI " + name);
                byte[] image = item.getValue();
                String lib = "lib/" + PlatformTarget.androidAbi(target) + "/libjnz_"
                        + DigestCodec.hex(DigestCodec.hash(image)).substring(0, 20) + ".so";
                if (entries.putIfAbsent(lib, image) != null) throw new IOException("APK native 库路径冲突 " + lib);
                archive.storedLibraries.add(lib);
            }
        }
        Path unsigned = work.resolve("unsigned.apk");
        log.accept("APK 资源路径混淆 " + resources.size() + " 项");
        archive.writeApk(unsigned);
        boolean signed = opt.get("apk-sign", "debug").equals("debug");
        Path ready = signed ? tools.sign(unsigned, work) : unsigned;
        if (signed && expectedCertificate != null && !expectedCertificate.equals(ApkSigning.certificate(tools, ready)))
            throw new IOException("实际输出签名与注入的证书摘要不一致，未发布 APK");
        byte[] resultReport = metadata(manifest, targets, dexNames.size(), originalClasses, signed, frontend, DigestCodec.hex(DigestCodec.hash(ready)));
        String protection = ",\n  \"androidProtection\":{\"signatureCheck\":" + (expectedCertificate != null)
                + ",\"certificateSha256\":" + (expectedCertificate == null ? "null" : Report.quote(expectedCertificate))
                + ",\"application\":" + (signatureApplication == null ? "null" : Report.quote(signatureApplication))
                + ",\"resourcePathsRenamed\":" + resources.size() + ",\"resourceMapping\":{"
                + resources.entrySet().stream().map(item -> Report.quote(item.getKey()) + ":" + Report.quote(item.getValue()))
                    .collect(java.util.stream.Collectors.joining(",")) + "}}\n}";
        String reportText = new String(resultReport, StandardCharsets.UTF_8);
        resultReport = (reportText.substring(0, reportText.lastIndexOf('}')) + protection).getBytes(StandardCharsets.UTF_8);
        listener.beforeReport();
        Archive.publish(output, stream -> Files.copy(ready, stream));
        publishReport(report, resultReport);
        listener.reportPublished(report);
        log.accept("APK 已写入 " + output + (signed ? "，调试签名已校验" : "，未签名"));
        log.accept("APK 报告 " + report);
    }

    private static boolean same(Path a, Path b) throws IOException {
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize())
                || Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b);
    }
    private static void option(List<String> args, String name, String value) { args.add("--" + name + "=" + value); }
    private static void removeOption(List<String> args, String name) { args.removeIf(s -> s.startsWith("--" + name + "=")); }
    private static int dexNumber(String name) { return name.equals("classes.dex") ? 1 : Integer.parseInt(name.substring(7, name.length() - 4)); }
    private static boolean signature(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.equals("META-INF/MANIFEST.MF") || upper.matches("META-INF/(SIG-[^/]*|[^/]+[.](SF|RSA|DSA|EC))");
    }
    private static void writeClasses(Path jar, Map<String, byte[]> classes) throws IOException {
        Archive archive = Archive.read(emptyJar(jar), false, InspectionProgress.NONE);
        archive.entries.putAll(classes);
        archive.writeJar(jar);
    }
    private static Path emptyJar(Path path) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) { }
        return path;
    }
    private static String abiTarget(String abi) {
        for (String target : PlatformTarget.ANDROID) if (PlatformTarget.androidAbi(target).equals(abi)) return target;
        return null;
    }
    private static Set<String> targets(Options opt, Set<String> detected) throws IOException {
        Set<String> chosen = new LinkedHashSet<>();
        String requested = opt.get("targets", "host");
        if (requested.equals("host") || requested.equals("auto")) chosen.addAll(detected.isEmpty() ? PlatformTarget.ANDROID : detected);
        else for (String token : requested.split(",", -1)) {
            String target = token.trim();
            if (!PlatformTarget.ANDROID.contains(target)) throw new IOException("APK 只能使用 Android 目标 " + target);
            chosen.add(target);
        }
        if (!chosen.containsAll(detected)) throw new IOException("APK native 目标必须覆盖已有库的全部 ABI " + detected);
        return chosen;
    }
    private static void verifyElf(byte[] data, String target, String name) throws IOException {
        if (data.length < 52 || data[0] != 127 || data[1] != 'E' || data[2] != 'L' || data[3] != 'F' || data[5] != 1)
            throw new IOException("APK native 库不是有效的小端 ELF " + name);
        int machine = (data[18] & 255) | (data[19] & 255) << 8;
        int expected = target.startsWith("aarch64-") ? 183 : target.startsWith("arm-") ? 40 : target.startsWith("x86_64-") ? 62 : 3;
        if (machine != expected || data[4] != (expected == 183 || expected == 62 ? 2 : 1))
            throw new IOException("APK 库目录与 ELF 架构不匹配 " + name);
    }
    private static byte[] metadata(ApkManifest manifest, Set<String> targets, int dex, int classes, boolean signed, byte[] frontend, String hash) {
        StringBuilder json = new StringBuilder("{\n  \"format\":\"apk\",\n  \"package\":").append(Report.quote(manifest.packageName))
                .append(",\n  \"minSdk\":").append(manifest.minSdk).append(",\n  \"inputDex\":").append(dex)
                .append(",\n  \"inputClasses\":").append(classes).append(",\n  \"signature\":").append(Report.quote(signed ? "debug-verified" : "unsigned"))
                .append(",\n  \"deviceExecutionVerified\":false,\n  \"targets\":[");
        boolean first = true;
        for (String target : targets) { if (!first) json.append(','); first = false; json.append(Report.quote(target)); }
        return json.append("],\n  \"sha256\":").append(hash == null ? "null" : Report.quote(hash))
                .append(",\n  \"frontend\":").append(new String(frontend, StandardCharsets.UTF_8)).append("\n}\n").toString().getBytes(StandardCharsets.UTF_8);
    }
    private static void publishReport(Path report, byte[] data) throws IOException { Archive.publish(report, out -> out.write(data)); }
}
