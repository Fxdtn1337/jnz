package dev.jnz;

import dev.jnz.backend.NativeCompiler;
import dev.jnz.backend.RustCompiler;
import dev.jnz.frontend.Frontend;
import dev.jnz.frontend.Program;
import dev.jnz.frontend.MethodSelector;
import dev.jnz.frontend.PreObfuscator;
import dev.jnz.frontend.transform.Pipeline;
import dev.jnz.frontend.transform.Transform;
import dev.jnz.gui.Workbench;
import dev.jnz.pack.Bundle;
import dev.jnz.protect.BytecodePass;
import dev.jnz.runtime.Bootstrap;
import dev.jnz.runtime.ArtifactVerifier;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

public final class Main {
    private Main() {}
    public static void main(String[] args) {
        try { execute(args, System.out::println); }
        catch (Exception | LinkageError error) {
            System.err.println("j2rust: " + error.getMessage());
            if (Boolean.getBoolean("jnz.debug")) error.printStackTrace();
            System.exit(1);
        }
    }

    public static void execute(String[] args, Consumer<String> log) throws Exception {
        execute(args, log, (methods, initializers, skipped) -> {});
    }

    public interface InspectionListener {
        void inspected(int methods, int initializers, int skipped);
        default void progress(String stage, int position, int total) {}
        default void beforeReport() {}
        default void reportPublished(Path file) {}
    }

    private static void publishReport(Path file, byte[] json, InspectionListener listener) throws IOException {
        listener.beforeReport();
        Archive.publish(file, out -> out.write(json));
        listener.reportPublished(file);
    }

    public static void execute(String[] args, Consumer<String> log, InspectionListener listener) throws Exception {
        if (CliInfo.isVersion(args)) {
            log.accept("J2Rust " + CliInfo.VERSION);
            return;
        }
        String help = CliInfo.requestedHelp(args);
        if (help != null) {
            log.accept(CliInfo.help(help));
            return;
        }
        if (args.length == 0 || args[0].equals("gui")) { Workbench.open(); return; }
        Options opt = new Options(args);
        if (opt.command.equals("verify")) {
            ArtifactVerifier.verify(opt.path("input"), opt.get("sha256", ""), log);
            return;
        }
        if (ApkPipeline.accepts(opt.path("input"))) {
            ApkPipeline.execute(opt, log, listener);
            return;
        }
        boolean emit = opt.command.equals("emit-rust");
        boolean standalone = opt.command.equals("obfuscate");
        boolean build = opt.command.equals("build") || emit || standalone;
        String nativeOutput = opt.get("native-output", "embedded");
        boolean external = opt.command.equals("build") && nativeOutput.equals("external");
        Path input = opt.path("input");
        Path output = build ? opt.path("output") : null;
        Path beside = build ? output : input;
        Path libraries = beside.resolveSibling(beside.getFileName() + ".native");
        Path report = opt.has("report") ? opt.path("report")
                : emit ? output.resolve("frontend.json")
                : beside.resolveSibling(beside.getFileName() + ".reports").resolve("frontend-skips.json");
        requireDifferent(input, report);
        if (Files.isDirectory(report)) throw new IOException("报告路径必须是文件 " + report);
        if (build) {
            requireDifferent(input, output);
            requireDifferent(output, report);
            if (!emit && Files.isDirectory(output)) throw new IOException("输出 JAR 不能是目录 " + output);
            if (external && (input.startsWith(libraries) || report.startsWith(libraries)
                    || Files.exists(libraries) && !Files.isDirectory(libraries)))
                throw new IOException("外置动态库需要独立的目录 " + libraries);
        }
        InspectionProgress progress = build ? InspectionProgress.NONE : listener::progress;
        progress.update("打开 JAR", 0, 0);
        if (!Files.isRegularFile(input)) throw new IOException("找不到输入 JAR · " + input);
        Archive archive = Archive.read(input, !build, progress);
        Map<String,byte[]> entries = archive.entries;
        if (build) Archive.checkWritable(entries);
        JarLayout jar = JarLayout.detect(entries);
        if (jar == JarLayout.SPRING_BOOT) {
            log.accept("识别到 Spring Boot JAR，仅处理 " + jar.classRoot + " 下的应用类。");
            // JarLauncher 通过这个目录条目建立应用类路径。
            entries.putIfAbsent(jar.classRoot, new byte[0]);
        }
        String mode = opt.get("pre-obfuscation", "full");
        Set<Transform> requestedTransforms = Transform.parse(opt.get("transforms", "off"));
        if (standalone && requestedTransforms.isEmpty()) throw new IllegalArgumentException("obfuscate 请用 --transforms 指定处理项");
        String include = opt.get("include", "*");
        String exclude = opt.get("exclude", "");
        LaunchEntry launch = standalone ? null : LaunchEntry.inspect(entries, opt.get("main-class", null));
        if (launch != null) include = launch.include(include);
        Map<String,Integer> transforms = "full".equals(mode)
                ? Pipeline.apply(entries, include, exclude, requestedTransforms, progress) : Collections.emptyMap();
        if (!transforms.isEmpty()) log.accept("扩展混淆命中 " + transforms);
        if (standalone) {
            archive.writeJar(output);
            String json = "{\n  \"status\": \"obfuscated\",\n  \"transforms\": " + Report.transforms(transforms) + "\n}\n";
            publishReport(report, json.getBytes(java.nio.charset.StandardCharsets.UTF_8), listener);
            log.accept("已写入 " + output);
            return;
        }
        Bundle.Layout layout = Bundle.plan(jar, opt.get("loader-bytecode-profile", "strong"),
                opt.get("loader-flow-profile", "strong"), opt.get("loader-string-cipher", "mixed"));
        boolean rejectJavaBridges = opt.get("java-bridges", "allow").equals("reject");
        PreObfuscator.Stats pre = new PreObfuscator.Stats();
        if (mode.equals("full")) pre = PreObfuscator.apply(entries, include, exclude, layout,
                opt.get("flow-profile", "strong"), opt.get("string-cipher", rejectJavaBridges ? "off" : "mixed"),
                (owner, method) -> launch != null && launch.required && launch.matches(owner, method.name, method.desc),
                BytecodePass.parse(opt.get("bytecode-profile", "strong")), progress);
        else if (!mode.equals("off")) throw new IllegalArgumentException("--pre-obfuscation 使用 full 或 off");
        pre.transforms = transforms;
        log.accept(summary("应用预混淆", pre));
        if (pre.oversizedMethods > 0)
            log.accept("有 " + pre.oversizedMethods + " 个方法预处理后可能超出 JVM 长度限制，按原字节码继续转换。");
        Frontend.Result result;
        try {
            result = Frontend.transform(entries, include, exclude, opt.strict,
                    layout.bootstrapOwner(), layout.bootstrapMethod(), rejectJavaBridges,
                    layout.literalOwner(), layout.literalBootstrap(), progress);
        } catch (Frontend.StrictFailure failure) {
            listener.inspected(0, 0, failure.skips.size());
            byte[] json = Report.render("strict-rejected", Collections.<Program>emptyList(), failure.skips, failure.jvmOnly,
                    Collections.<Integer>emptySet(), Collections.<Frontend.Initializer>emptyList(), pre,
                    0, 0, "", 0, 0, launch);
            publishReport(report, json, listener);
            throw new IOException("严格模式拒绝 " + failure.skips.size() + " 项。报告 " + report, failure);
        }
        listener.inspected(result.programs.size() - result.initializers.size(), result.initializers.size(), result.skips.size());
        if (launch != null) {
            log.accept("主入口 " + launch.binaryName + "，" + (launch.converted(result.programs)
                    ? "已转换，" + launch.javaBridges(result.programs) + " 个 JVM 链接桥。" : "未转换。"));
            try {
                launch.verify(result.programs);
                if (build && !emit) launch.apply(entries);
            } catch (IOException error) {
                byte[] json = Report.render("entry-rejected", result.programs, result.skips, result.jvmOnly,
                        Collections.<Integer>emptySet(), result.initializers, pre, 0, 0, "",
                        result.compactedPools, result.preservedPools, launch);
                publishReport(report, json, listener);
                throw new IOException(error.getMessage() + "。报告 " + report, error);
            }
        }
        log.accept("可转换 " + (result.programs.size() - result.initializers.size()) + " 个普通方法，抽取 "
                + result.initializers.size() + " 个初始化器代码段，跳过 " + result.skips.size() + " 项。");
        if (!result.jvmOnly.isEmpty())
            log.accept("JVM 保留 " + result.jvmOnly.size() + " 个只调用 this() 或 super() 的构造器，详见报告 jvmOnly。");
        int javaBridges = result.programs.stream().mapToInt(Program::javaBridges).sum();
        log.accept("选中方法需要 " + javaBridges + " 个 JVM 链接桥，已重建 "
                + result.compactedPools + " 个 class 的常量池。");
        if (!build || result.programs.isEmpty()) {
            byte[] json = Report.render("inspected", result.programs, result.skips, result.jvmOnly, Collections.<Integer>emptySet(),
                    result.initializers, pre, 0, 0, "", result.compactedPools, result.preservedPools, launch);
            publishReport(report, json, listener);
            log.accept("报告 " + report);
            if (build) throw new IOException("没有符合条件且可转换的方法");
            return;
        }
        int chunk = nativeOutput.equals("embedded") ? opt.size("shard-size", 1 << 20) : 0;
        int budget = opt.size("module-size", 1 << 20);
        String backend = opt.get("native-backend", "rust");
        if (!backend.equals("rust") && (!backend.equals("zig") || emit))
            throw new IllegalArgumentException("原生后端使用 rust 或 zig，emit-rust 只生成 Rust");
        Set<Integer> direct = new HashSet<Integer>();
        String coverage = opt.get("vm-coverage", emit ? "direct" : "full");
        if (coverage.equals("direct") && !opt.has("vm-include")) {
            for (Program p : result.programs) if (p.handlers.length == 0) direct.add(p.id);
            int fallback = result.programs.size() - direct.size();
            log.accept("直编 " + direct.size() + " 个方法，" + fallback + " 个带异常处理表的方法使用 VM。");
        } else if (coverage.equals("partial")) {
            String selected = opt.get("vm-include", "").trim();
            if (selected.isEmpty()) throw new IllegalArgumentException("部分 VM 模式必须指定 --vm-include");
            boolean matched = false;
            int fallback = 0;
            Map<String, Frontend.Initializer> origins = new HashMap<>();
            for (Frontend.Initializer item : result.initializers) origins.put(item.entry + "#" + item.helperName, item);
            for (Program p : result.programs) {
                Frontend.Initializer source = origins.get(p.entry + "#" + p.name);
                boolean selectedVm = source == null ? MethodSelector.matchesProgram(selected, p)
                        : MethodSelector.matchesProgram(selected, p.owner, source.name, source.descriptor);
                if (selectedVm) matched = true;
                else if (p.handlers.length == 0) direct.add(p.id);
                else fallback++;
            }
            if (!matched) throw new IllegalArgumentException("--vm-include 没有匹配到可转换的方法");
            if (fallback > 0) log.accept(fallback + " 个带异常处理表的方法使用 VM。");
        } else if (!coverage.equals("full") || opt.has("vm-include")) {
            throw new IllegalArgumentException("使用 --vm-coverage direct、full 或 partial --vm-include GLOB");
        }
        int requestedBridges = opt.bridgeCount();
        List<List<Program>> groups = group(result.programs, budget, requestedBridges);
        log.accept("JNI 桥接组 " + groups.size() + " 个，每个类使用同一个桥接组。");
        Set<String> targets = new LinkedHashSet<String>();
        for (String target : opt.get("targets", "host").split(",", -1)) {
            target = target.trim();
            if (target.equals("host")) target = Bootstrap.hostTarget();
            if (!NativeCompiler.supportedTargets().contains(target))
                throw new IllegalArgumentException("不支持的目标 " + target);
            targets.add(target);
        }
        String zig = emit ? null : opt.zig();
        String rustc = !emit && backend.equals("rust") ? opt.rustc() : null;
        if (rustc != null) log.accept("Rust " + rustc);
        if (!emit) {
            log.accept((backend.equals("rust") ? "JNI 辅助库 Zig " : "Zig ") + zig);
        }
        Path workParent = emit ? output : opt.has("work-dir") ? opt.path("work-dir")
                : output.resolveSibling(output.getFileName() + ".build");
        Files.createDirectories(workParent);
        Path work = Files.createTempDirectory(workParent, "run-");
        log.accept("生成源码与编译日志 " + work);
        Map<Path, Path> externalFiles = new LinkedHashMap<>();
        for (int groupId = 0; groupId < groups.size(); groupId++) {
            List<Program> group = groups.get(groupId);
            Map<Integer, String> classes = new LinkedHashMap<>();
            for (Program p : group) classes.putIfAbsent(p.classId, p.nativeOwner);
            Bundle.Group bridge = layout.group(groupId);
            if (emit) {
                Path sources = RustCompiler.emit(group, work.resolve("group-" + groupId), direct,
                        bridge.owner(), bridge.registerMethod(), layout.bootstrapOwner(), layout.bootstrapMethod());
                log.accept("Rust 源码 " + sources);
                continue;
            }
            Bundle.addGroup(entries, layout, groupId, classes);
            for (String target : targets) {
                log.accept("编译 " + target + "，模块 " + groupId + "，" + group.size() + " 个方法");
                Path directory = work.resolve(target).resolve("group-" + groupId);
                List<Path> library = backend.equals("rust")
                        ? RustCompiler.compile(group, directory, target, zig, rustc, direct,
                                bridge.owner(), bridge.registerMethod(), layout.bootstrapOwner(), layout.bootstrapMethod(),
                                opt.has("android-ndk") ? opt.path("android-ndk").toString() : null, Integer.parseInt(opt.get("android-api", "26")))
                        : NativeCompiler.compile(group, directory, target, zig, direct,
                                bridge.owner(), bridge.registerMethod(), layout.bootstrapOwner(), layout.bootstrapMethod(),
                                opt.has("android-ndk") ? opt.path("android-ndk").toString() : null, Integer.parseInt(opt.get("android-api", "26")));
                if (library.size() != 1) throw new IOException("模块产物数量异常 " + directory);
                if (external) {
                    String relative = Bundle.addExternal(entries, layout, target, groupId, library.get(0));
                    externalFiles.put(libraries.resolve(relative), library.get(0));
                } else if (nativeOutput.equals("direct")) {
                    String path = Bundle.addDirect(entries, layout, target, groupId, library.get(0));
                    archive.storedLibraries.add(path);
                    log.accept("直输 DLL " + path);
                } else {
                    Bundle.addModule(entries, layout, target, groupId, library.get(0), chunk, opt.get("loader-codec", "auto"));
                }
            }
        }
        String integrity = opt.get("integrity", "module");
        if (!emit) {
            // 桥接类已写入，与 Bootstrap 同包。先完成模块描述符，再计算最终条目摘要。
            Frontend.updateModulePackages(entries, layout.group(0).owner());
            Bundle.addRuntime(entries, layout, integrity.equals("jar"));
            log.accept(summary("Loader 混淆", layout.loaderStats));
            log.accept("运行时完整性 " + integrity);
            log.accept("已注入并处理 " + layout.runtimeClassCount() + " 个 Loader 和 JNI 桥接类。");
        }
        byte[] json = Report.render(emit ? "rust-source" : "built", result.programs, result.skips, result.jvmOnly, direct,
                result.initializers, pre, groups.size(), emit ? 0 : layout.runtimeClassCount(), backend,
                result.compactedPools, result.preservedPools, launch, externalFiles.keySet().stream()
                        .map(path -> output.getParent().relativize(path).toString().replace(File.separatorChar, '/'))
                        .collect(java.util.stream.Collectors.toList()), archive.storedLibraries, integrity, layout.loaderStats);
        // 报告单独交付，避免在分发 JAR 中附带完整的源码方法映射。
        if (emit) {
            publishReport(report, json, listener);
            log.accept("源码报告 " + report);
            return;
        }
        // Publish immutable, digest-named modules before atomically replacing the JAR.
        for (Map.Entry<Path, Path> item : externalFiles.entrySet()) {
            Archive.publish(item.getKey(), out -> Files.copy(item.getValue(), out));
            log.accept("外置动态库 " + item.getKey());
        }
        archive.writeJar(output);
        publishReport(report, json, listener);
        log.accept("输出 " + output + "（" + targets.size() + " 个平台，每平台 " + groups.size() + " 个模块）");
        log.accept("报告 " + report);
    }

    private static String summary(String scope, dev.jnz.protect.ProtectionStats stats) {
        return scope + " 字符串 " + stats.literals + "（AES " + stats.aesLiterals + "、ChaCha20 "
                + stats.chachaLiterals + "、XOR " + stats.xorLiterals + "），整数 " + stats.numbers
                + "、算术 " + stats.arithmetic + "、位运算 " + stats.bitwise + "、自增 " + stats.increments
                + "、比较 " + stats.comparisons + "、switch " + stats.switches
                + "、局部槽 " + stats.localSlots + "、浮点 " + stats.floats + "、改名 " + stats.localNames
                + "、调试信息 " + stats.debugEntries + "、方法重排 " + stats.shuffledMethods
                + "、共享返回 " + stats.sharedReturns + "，" + stats.jumps + " 条跳边进入 " + stats.dispatchers + " 个分派块。";
    }

    private static void requireDifferent(Path a, Path b) throws IOException {
        if (a.equals(b) || Files.exists(a) && Files.exists(b) && Files.isSameFile(a,b))
            throw new IOException("输入、输出和报告必须使用独立路径 " + a);
    }

    private static List<List<Program>> group(List<Program> programs, int budget, int requested) {
        Map<Integer,List<Program>> classes = new LinkedHashMap<Integer,List<Program>>();
        for (Program p : programs) classes.computeIfAbsent(p.classId, k -> new ArrayList<Program>()).add(p);
        List<List<Program>> groups = new ArrayList<List<Program>>();
        List<Program> current = null;
        String previous = null;
        long used = 0;
        for (List<Program> methods : classes.values()) {
            String owner = methods.get(0).owner;
            int slash = owner.lastIndexOf('/');
            String pkg = slash < 0 ? "" : owner.substring(0, slash);
            long size = 0;
            for (Program method : methods) size += 9L * (method.code.length / 3);
            if (current == null || !pkg.equals(previous) || used + size > budget) {
                current = new ArrayList<Program>();
                groups.add(current);
                used = 0;
            }
            previous = pkg;
            current.addAll(methods);
            used += size;
        }
        while (groups.size() < requested) {
            int selected = -1, largest = 1;
            for (int i = 0; i < groups.size(); i++) {
                int count = countClasses(groups.get(i));
                if (count > largest) {
                    selected = i;
                    largest = count;
                }
            }
            if (selected < 0) break;
            List<Program> methods = groups.get(selected);
            int middleClass = largest / 2;
            int split = 1;
            for (; split < methods.size(); split++) {
                if (methods.get(split).classId != methods.get(split - 1).classId && --middleClass == 0) break;
            }
            groups.set(selected, new ArrayList<>(methods.subList(0, split)));
            groups.add(selected + 1, new ArrayList<>(methods.subList(split, methods.size())));
        }
        return groups;
    }

    private static int countClasses(List<Program> methods) {
        int count = 0, previous = -1;
        for (Program method : methods) {
            if (method.classId != previous) count++;
            previous = method.classId;
        }
        return count;
    }
}
