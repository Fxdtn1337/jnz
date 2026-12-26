package dev.jnz;

import java.util.Arrays;

/** CLI 和 GUI 共用的版本与命令说明。 */
public final class CliInfo {
    public static final String VERSION = version();
    public static final String Versions = "2.3.0";
    private static final String BANNER = "J2Rust " + VERSION + "  |  JVM 字节码 → Rust / JNI";
    private static final String CONFIG = "  --config FILE      读取 UTF-8 .properties，命令行同名选项优先\n";
    private static final String FILTER = "  --include GLOB     选择包、类、方法或注解，逗号分隔，默认 *\n"
            + "  --exclude GLOB     从已选集合中排除，逗号分隔\n"
            + "  --strict           已选方法无法转换时终止，可用 --no-strict 覆盖配置\n"
            + "  --java-bridges allow|reject  reject 在选中方法无法无桥转换时中止\n"
            + "  --main-class auto|CLASS  强制转换应用入口，auto 对 Spring Boot JAR 读取 Start-Class\n"
            + "  --report FILE      指定 JSON 报告路径\n";
    private static final String TRANSFORMS = "  --transforms off|all|LIST  扩展混淆，默认 off，多项用逗号分隔\n"
            + "      FlowIRRoundTrip,SSARoundTrip,ControlflowFlatteningSSA,ControlflowFlattening,ControlflowJump\n"
            + "      ArithmeticSubstitute,NumberBasicEncrypt,StringArrayedEncrypt,RuntimeMaterial,AntiLLM\n";
    private static final String MASKS = TRANSFORMS + "  --flow-profile off|balanced|strong     默认 strong，双层分派\n"
            + "  --bytecode-profile strong|off|LIST     默认 strong，或逗号分隔选择以下混淆项\n"
            + "      numbers,floats,arithmetic,bitwise,increments,comparisons,switches,locals,methods,names,debug\n"
            + "  --string-cipher off|xor|aes|chacha20|mixed  默认 mixed，拒绝桥接时默认 off\n"
            + "  --pre-obfuscation full|off             控制转换前的混淆，默认 full\n";
    private static final String PROTECTION = MASKS
            + "  --vm-coverage direct|full|partial      build 默认 full，emit-rust 默认 direct\n"
            + "  --vm-include GLOB                      partial 模式选取 VM 方法\n"
            + "  --jni-bridges N                        桥接组目标数，1–256\n"
            + "  --module-size SIZE                     每批 IR 预算，默认 16M，支持 K/M\n"
            + "  --module-methods N                     每批方法数目标，默认 4096，0 不限\n"
            + "  --module-scope global|package           默认 global 跨包合并，package 按包分组\n";

    private CliInfo() {}

    public static boolean isVersion(String[] args) {
        return args.length == 1 && Arrays.asList("--version", "-V", "version").contains(args[0]);
    }

    /** 返回目标命令，空字符串表示总帮助，null 表示执行命令。 */
    public static String requestedHelp(String[] args) {
        if (args.length == 0) return null;
        if (isHelpFlag(args[0])) return "";
        if (args[0].equals("help")) return args.length < 2 ? "" : args[1];
        if (args.length == 2 && isHelpFlag(args[1])) return args[0];
        return null;
    }

    public static String help(String command) {
        switch (command) {
            case "":
                return BANNER + "\n\n"
                        + "用法  java -jar j2rust.jar [命令] [选项]，无参数时打开桌面工作台\n"
                        + "  obfuscate  只运行 --transforms 选择的 Java 字节码处理项\n"
                        + "  gui        打开桌面工作台\n"
                        + "  inspect    查看可转换的方法和跳过原因\n"
                        + "  verify     对照可信 SHA-256 核验交付 JAR、内置模块和外置库\n"
                        + "  build      编译 JNI 库并输出受保护的 JAR\n"
                        + "  emit-rust  导出 Rust 源码和方法映射\n"
                        + "  --version  显示版本\n"
                        + "  help CMD   查看指定命令，例如 help build";
            case "gui":
                return BANNER + "\n\njava -jar j2rust.jar\n"
                        + "在“编译环境”中可多选目标平台，默认选中本机。也可以使用 gui 命令启动。";
            case "verify":
                return BANNER + "\n\njava -jar j2rust.jar verify --input APP.jar --sha256 HEX\n"
                        + "使用可信发布记录中的 64 位十六进制 JAR 摘要。逐片核验全部目标的内置模块并检查外置库，不运行应用。";
            case "obfuscate":
                return BANNER + "\n\njava -jar j2rust.jar obfuscate --input APP.jar --output OUT.jar --transforms LIST\n"
                        + CONFIG + TRANSFORMS + "  --include GLOB  --exclude GLOB  --report FILE\n";
            case "inspect":
                return BANNER + "\n\njava -jar j2rust.jar inspect --input APP.jar [选项]\n\n"
                        + CONFIG + FILTER + MASKS
                        + "\n例如  inspect --config j2rust.example.properties --include Window";
            case "build":
                return BANNER + "\n\njava -jar j2rust.jar build --input APP.jar --output PROTECTED.jar [选项]\n\n"
                        + CONFIG + FILTER + PROTECTION
                        + "  --native-backend rust|zig     默认 rust\n"
                        + "  --native-output embedded|direct|external  JAR 内分片（默认）、JAR 内原样存放、外置库\n"
                        + "  --integrity module|jar  默认校验原生模块，jar 在首次 JNI 绑定前另校验 JAR 条目\n"
                        + "  --targets host|TRIPLE,...     默认 host，例如 x86_64-windows-gnu\n"
                        + "  --rustc FILE / --zig FILE     指定本地编译器\n"
                        + "  --android-ndk DIR           本地 Android NDK，或设置 ANDROID_NDK_HOME\n"
                        + "  --android-tools DIR         DEX 与签名工具，默认 out/tools/android\n"
                        + "  --android-java FILE         Android 工具使用的 Java 17+\n"
                        + "  --android-api N             native API，APK 默认读取 minSdkVersion\n"
                        + "  --apk-mode both|bytecode|native  APK 处理方式，默认 both\n"
                        + "  --apk-sign debug|unsigned   APK 默认调试签名并验证\n"
                        + "  --apk-signature-check signer|off  默认注入 Application 签名校验\n"
                        + "  --apk-cert-sha256 HEX        未签名输出最终证书的 SHA-256\n"
                        + "  --apk-resources rename|off   默认同步混淆资源文件路径\n"
                        + "  --shard-size SIZE            单个资源分片大小，支持 K/M\n"
                        + "  --loader-bytecode-profile strong|off|LIST  单独选择 Loader 的指令混淆项\n"
                        + "  --loader-flow-profile off|balanced|strong  默认 strong\n"
                        + "  --loader-string-cipher off|xor|aes|chacha20|mixed  默认 mixed\n"
                        + "  --loader-codec auto|raw|deflate  默认 auto，按分片选择编码\n"
                        + "  --work-dir DIR               保留生成源码、模块与构建日志的位置\n"
                        + "\n例如  build --config j2rust.example.properties --jni-bridges 4";
            case "emit-rust":
                return BANNER + "\n\njava -jar j2rust.jar emit-rust --input APP.jar --output DIR [选项]\n\n"
                        + CONFIG + FILTER + PROTECTION
                        + "\n按组写入 module.rs、vm.rs 和所需数据。方法映射位于输出目录中的 frontend.json。";
            default:
                throw new IllegalArgumentException("未知帮助命令 " + command + "，可用 --help 查找命令");
        }
    }

    private static boolean isHelpFlag(String token) {
        return "--help".equals(token) || "-h".equals(token);
    }

    private static String version() {
        String value = CliInfo.class.getPackage().getImplementationVersion();
        return value == null ? Versions : value;
    }
}
