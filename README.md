# J2Rust

<img src="src/main/resources/dev/jnz/gui/logo.png" alt="J2Rust Logo" width="112">

喜欢不妨点个star

扩展混淆来源于grunt混淆器[grunt](https://github.com/SpartanB312/Grunt)

部署前用目标 JDK 和平台跑一遍原包与转换包的回归，再核对构建报告中的跳过项、初始化器和 JVM 链接桥。

J2Rust 把 JAR 里的 Java 方法编译成 Rust 和 JNI 动态库。构建完成后，调用方仍然使用原来的 JAR 入口。想知道哪些方法会被转换，可以先运行 `inspect`。想看生成的 Rust，可以运行 `emit-rust`。

## Releases

| 版本 | 说明 |
| --- | --- |
| `2.3.0` | [下载 JAR、源码和 Android 工具](https://github.com/Fxdtn1337/jnz/releases/tag/v2.3.0)。新增 APK、多 DEX、四 ABI JNI、签名校验和资源路径混淆。 |
| `2.2.1` | [下载 JAR 和源码](https://github.com/Fxdtn1337/jnz/releases/tag/v2.2.1)。检查方法时显示进度并支持取消，降低大资源包的内存占用，支持旧版 Eclipse 启动类。 |
| `2.2.0` | [下载 JAR 和源码](https://github.com/Fxdtn1337/jnz/releases/tag/v2.2.0)。新增「直输 DLL」，可在一个 JAR 中交付完整动态库。 |
| `2.1.0` | [下载 JAR 和源码](https://github.com/Fxdtn1337/jnz/releases/tag/v2.1.0)。支持 Spring Boot 可执行 JAR、外置动态库和交付核验，新增独立字节码混淆命令并更新桌面工作台。 |
| `2.0.0` | [下载 JAR 和源码](https://github.com/Fxdtn1337/jnz/releases/tag/v2.0.0)。普通方法调用、字段访问和类型操作通过共享运行时解析，减少转换后业务类中的 JVM 链接桥。 |
| `1.0.1` | [下载 JAR 和源码](https://github.com/Fxdtn1337/jnz/releases/tag/v1.0.1)。新增主入口检查、指定和强制转换。 |
| `1.0.0` | [下载 JAR 和源码](https://github.com/Fxdtn1337/jnz/releases/tag/v1.0.0)。扩展 Rust/JNI 执行覆盖，更新 VM 与资源分片格式。 |
| `0.1.0` | 首版已上传 GitHub。下载入口见 [GitHub Releases](https://github.com/Fxdtn1337/jnz/releases)。 |
| `0.2.0` | [下载 JAR 和源码](https://github.com/Fxdtn1337/jnz/releases/tag/v0.2.0)。新增构建配置、分命令帮助和混淆选项，移除了旧版许可证系统。 |

各版本的功能变化见 [更新日志](CHANGELOG.md)。

## 快速开始

准备 Java 8 或兼容的较新 JDK、Rust 工具链和 Zig。Rust 需要安装目标平台的标准库和链接器。编译工具依赖的 Java 库在 `libs/`，已缓存 Gradle 7.6.4 的环境可离线构建。

```powershell
.\gradlew.bat --offline build
java -jar out\j2rust.jar --version
java -jar out\j2rust.jar
```

直接运行 JAR 会打开桌面工作台。原来的 `gui` 命令也可使用，命令行帮助用 `--help` 查看。

点击「检查方法」后，底部显示当前阶段、条目进度和用时。可以切换页面或点击「取消检查」。取消会在当前处理步骤结束后生效，并保留上一次写出的报告。检查时只读取类文件、清单和其他条目名称，构建时才读取完整资源。

打开「编译环境」，点选一个或多个目标平台。Windows、Linux GNU、Linux musl 和 macOS 均提供 x64、ARM64，Android 提供四种 ABI，共 12 个目标。默认跟随本机，点击「仅本机」恢复默认，点击「全选」选择全部目标。配置文件仍使用逗号分隔的 `targets` 列表。

## APK 与 Android native

可以拖入 APK 或直接将 `.apk` 传给 `build`、`inspect`、`obfuscate`。程序读取二进制 Manifest、合并处理多个 DEX，再通过 D8 写回 DEX。资源文件内容、资源 ID、逻辑资源名称和原有 `.so` 保留，输出为重新签名的 APK。输入原包会保留。启用签名检查时按需修改 Manifest 的 Application 入口，资源混淆会同步更新资源表中的文件路径。

第一次安装本地依赖需要网络。之后构建使用缓存的工具。下面的命令安装 DEX、签名工具以及官方 NDK r27d 的 API 26 链接文件，供 Zig 使用。完整 NDK 也可通过 `--android-ndk` 或 `ANDROID_NDK_HOME` 指定。

```powershell
python scripts/setup_android_tools.py --ndk-api 26
java -jar out/j2rust.jar build --input app.apk --output app-protected.apk
```

APK 默认 `apk-mode=both`，应用字节码预混淆后将可转换方法编译成 Android JNI 库，默认使用 Zig。`apk-mode=bytecode` 仅处理字节码，`apk-mode=native` 关闭应用预混淆后执行 native 转换。已有的第三方 `.so` 会保留，native 保护应用于本次转换的 Java 方法。

```powershell
java -jar out/j2rust.jar build --input app.apk --output app-bytecode.apk --apk-mode bytecode
java -jar out/j2rust.jar build --input app.apk --output app-native.apk --apk-mode native
java -jar out/j2rust.jar inspect --input app.apk --report out/apk-inspect.json
```

APK 的 `targets=host` 或 `auto` 会从 `lib/<ABI>/*.so` 识别原包架构。没有 native 库时编译全部四种 Android ABI。有已有库时，显式指定的目标必须覆盖它们的全部 ABI。桌面选择 APK 时自动切到 Zig，运行时以当前进程架构识别 Android，防止把 ARM32 进程当成 ARM64。

| Android ABI | 编译目标 | Rust 标准库目标 |
| --- | --- | --- |
| `arm64-v8a` | `aarch64-linux-android` | `aarch64-linux-android` |
| `armeabi-v7a` | `arm-linux-androideabi` | `armv7-linux-androideabi` |
| `x86_64` | `x86_64-linux-android` | `x86_64-linux-android` |
| `x86` | `x86-linux-android` | `i686-linux-android` |

生成的 SO 使用 Bionic libc 并设置 16 KB ELF 段对齐。模块校验目录和完整模块放在 APK 的 `assets/META-INF/jnz/` 下，同时把生成的 SO 放入标准 `lib/<ABI>/` 目录。运行时按当前 ABI 校验该库，再调用 `System.loadLibrary`，兼容系统提取与 APK 内映射。ZIP 中原样存放的 SO 条目按 16 KB 对齐，`resources.arsc` 按未压缩、4 字节对齐写入。APK 默认使用完整模块交付和模块摘要校验。

默认启用 `apk-signature-check=signer`，在 `Application.onCreate` 的业务代码前校验当前签名证书的 SHA-256。没有自定义 Application 时生成一个入口，有自定义 Application 时注入已有方法或生成 `onCreate`。API 28 及以上读取 `SigningInfo.getApkContentsSigners()`，API 26–27 读取 `PackageInfo.signatures`。当前支持单一签名证书，缺少证书、证书不匹配或出现多个当前签名者会抛出 `SecurityException`。

默认启用 `apk-resources=rename`，对 `resources.arsc` 全局字符串池引用的 `res/` 文件做等长随机改名，同步修改资源表和 DEX 中完全匹配的字面路径。资源 ID、`R` 类引用、逻辑资源名称和资源文件内容保持一致，`.9.png` 后缀保留。`assets/` 文件路径保持原样。使用原始资源路径进行拼接、自有 native 文件操作的应用可设置 `--apk-resources off`。

```powershell
java -jar out/j2rust.jar build --input app.apk --output app-protected.apk --apk-signature-check signer --apk-resources rename
```

`android-api` 默认读取 APK 的 `minSdkVersion`，必须与本地 NDK 的 API 链接文件对应，且不能高于原包的最低 SDK。native Loader 使用 `java.lang.invoke` 和 `java.nio.file`，因此 native 和 both 模式要求原包 `minSdkVersion >= 26`。仅字节码模式按原最低 SDK 输出 DEX。DEX 转换失败、原生库架构不匹配或 D8 失败时不会发布输出 APK，诊断保存在工作目录。

签名默认采用 `apk-sign=debug`，输出后验证签名，并核对注入的证书摘要。调试签名与原证书不同，发布到应用商店时使用 `--apk-sign unsigned --apk-cert-sha256 <最终发布证书摘要>`，然后用自己的发布密钥签名。使用 Play App Signing 时填写实际分发 APK 的应用签名证书摘要。`--apk-signature-check off` 可关闭注入。原应用的已有签名校验、服务器证书绑定和系统签名权限需要由应用维护者重新确认。当前流程处理完整 APK，分包安装中的资源或 ABI 拆分 APK 需要先合并。

Rust 后端需要另外安装对应 Android 标准库以及完整 NDK 的 Clang 链接器，链接文件子集只供 Zig 使用。DEX 与签名工具需要 Java 17，可用 `--android-java` 指定。工具目录默认 `out/tools/android`，也可设置 `--android-tools`。

```powershell
python scripts/verify_apk.py
python scripts/verify_apk_signatures.py
```

回归会生成双 DEX 样例，验证字节码输出、签名、资源保留、四 ABI ELF 和自动架构选择。安装本地 AAPT2 和 Android 框架 JAR 后，还会编译真实资源表并验证改名结果。签名入口回归在 Android 公共 API 测试桩上覆盖 API 26、28、35 的正确证书、错误证书、零签名和多签名，以及默认与自定义 Application。设备安装与 ART 执行状态单列在报告中，离线构建验证不会将它标记为已通过。

Windows 上可通过 `python scripts/setup_android_tools.py --verification-tools --ndk-api 26` 安装资源回归所需的 AAPT2 与框架 JAR。工具版本与 SHA-256 固定在安装脚本中，NDK 文件按官方 ZIP 的成员 CRC 和长度核验。

仓库附带一个 SnakeGame 样例。下面的命令先查看 `Window`，再使用仓库内的配置构建整个样例。

```powershell
java -jar out\j2rust.jar inspect --input demo\SnakeGame.jar --include Window
java -jar out\j2rust.jar build --config j2rust.example.properties
java -Xverify:all -jar out\SnakeGame-configured.jar
```

如果只想看 Rust 源码，直接导出即可。方法 ID 和原始签名在同目录下的 `frontend.json`。

```powershell
java -jar out\j2rust.jar emit-rust --input demo\SnakeGame.jar --output out\SnakeGame-source --include Window
```

## Spring Boot 可执行 JAR

直接选择 Gradle `bootJar` 或 Maven `repackage` 生成的可执行 JAR。命令行和工作台会自动识别标准的 `BOOT-INF/classes/` 布局。工作台的「主类入口」填 `auto` 可以要求转换应用的 `main`。包名、类名和注解规则使用 JVM 内部名称，省略 `BOOT-INF/classes/` 前缀。

```powershell
java -jar out\j2rust.jar inspect --input app.jar --main-class auto
java -jar out\j2rust.jar build --input app.jar --output app-native.jar --main-class auto --include 'com/example/service/*' --integrity jar
java -Xverify:all -jar app-native.jar
```

上例会选择 `com/example/service/` 下的方法，并额外要求转换清单中 `Start-Class` 的入口。使用 `--main-class com.example.OtherApplication` 可替换 `Start-Class`，保留 `Main-Class` 指向的 Spring Boot 启动器。报告中 `entrypoint.class` 是应用类，`entrypoint.launcher` 是启动器，`methods[].entry` 是实际归档路径。

J2Rust 只处理应用类，将 JNI 桥、运行时和模块资源放到应用类路径。根目录下的启动器、分层索引、类路径索引和嵌套库内容保持原样。`BOOT-INF/lib/` 下的依赖使用 ZIP 的 `STORED` 方式写出，并保留解包标记。内置模块和 `--native-output external` 均可用。这里的启动方式是 `java -jar`，不包含可执行 WAR、展开目录或带前置 Shell 脚本的直接启动。

### Spring Boot 回归

独立样例会在 `127.0.0.1` 的随机端口启动 Web 应用，调用控制器，检查注入的服务和配置，随后关闭服务。使用 JDK 17 运行 Gradle。首次构建样例需要缓存对应版本的插件和 Web 依赖，之后验证脚本以离线模式构建。

```powershell
.\gradlew.bat -p scripts/spring-boot bootJar
python scripts/verify_spring_boot.py
.\gradlew.bat -p scripts/spring-boot -Pboot3 bootJar
python scripts/verify_spring_boot.py --boot3 --java "$env:JAVA_HOME\bin\java.exe"
```

## 直输 DLL 到 JAR

在「项目文件 → 交付格式」选择「直输 DLL」，或设置 `native-output=direct`。只需分发一个 JAR。每个目标平台的每个 JNI 模块都有一个完整的 `module.dll`、`module.so` 或 `module.dylib` 条目，路径见构建报告的 `directLibraries`。

```powershell
java -jar out\j2rust.jar build --input demo\SnakeGame.jar --output out\SnakeGame-direct.jar --native-output direct --main-class auto
jar tf out\SnakeGame-direct.jar | Select-String 'module\.(dll|so|dylib)$'
```

直输模式按 ZIP 的 `STORED` 方式写入编译器生成的完整文件，跳过分片、帧编码、压缩和额外加密。分片大小和分片编码选项会停用。运行时把选中的库复制到系统临时目录，校验长度与 SHA-256 后调用 `System.load`。如需校验 JAR 中的 Markdown 和其他资源，选择「转换规则 → 运行时完整性 → 原生模块和 JAR 条目」，或添加 `--integrity jar`。

## 外置动态库

在桌面工作台的「项目文件」页拖入 JAR，将「交付格式」设为「外置库 · JAR + 动态库目录」，点击「开始构建」。命令行可用同一设置。

```powershell
java -jar out\j2rust.jar build --input demo\SnakeGame.jar --output out\SnakeGame-native.jar --native-output external --main-class auto
java -Xverify:all -jar out\SnakeGame-native.jar
```

分发时把 `SnakeGame-native.jar` 和 `SnakeGame-native.jar.native\` 放在同一目录。Windows 动态库位于平台子目录中，例如 `x86_64-windows-gnu\`。重命名 JAR 时同步重命名配套目录。不同构建可以共用目录，当前构建需要的文件列在报告的 `externalLibraries` 中，路径相对于输出 JAR 所在目录。

启动时按当前 JVM 架构选择模块，并校验库的长度和 SHA-256。如遇缺失或校验失败，请恢复同一次构建的文件。外置模式无需配置分片大小和编码。

## 运行时完整性

在工作台「转换规则 → 运行时完整性」选择「原生模块和 JAR 条目」，或在配置中写入 `integrity=jar`。命令行示例使用单独的输出路径。

```powershell
java -jar out\j2rust.jar build --input demo\SnakeGame.jar --output out\SnakeGame-checked.jar --integrity jar
java -Xverify:all -jar out\SnakeGame-checked.jar
```

| 模式 | 检查范围 |
| --- | --- |
| `module`（默认） | 加载时校验模块目录、路由、索引及所用动态库，内置模式还校验分片。 |
| `jar` | 保留模块检查。首次 JNI 绑定前再读取本地 JAR，核对条目数、名称、解压长度和内容的 SHA-256。范围包括应用类、资源、清单、模块和加载器，排除存放根摘要的一个类。 |

构建报告的 `integrity` 字段记录实际模式。每个加载器首次校验成功后缓存结果。增删、改名、重名或更改条目内容都会导致绑定失败。只调整 ZIP 顺序、压缩方式或时间戳不影响结果。大包会增加首次绑定的读取开销。需要在构建后签名、展开到目录或修改资源的项目请使用 `module`。

检查发生在首次绑定时，之前运行的 Java 代码及校验后的内存变化不在检查范围内。根摘要与程序一起分发，无法独立证明发布者身份。请从可信渠道获取整包摘要，并用下面的命令在启动前核验。离线回归可运行 `python scripts/verify_jar_integrity.py`。

## 核验已有交付包

在可信构建机上完成最终签名等发布步骤后，单独保存 JAR 的 SHA-256。接收方从可信发布记录取得这个值，填入下面的命令。

```powershell
$expected = Read-Host '请输入发布记录中的 JAR SHA-256'
java -jar out\j2rust.jar verify --input out\SnakeGame-native.jar --sha256 $expected
```

`verify` 只读检查已有 J2Rust 交付物，无需 Rust、Zig 或重新混淆。它先核对整个 JAR，再检查目录、元数据和所有目标平台的模块。内置模块逐片解码，核对分片、存储帧流和完整模块的摘要。外置库按索引核对长度和摘要。缺失或不匹配时退出码为 1。命令不会写出或加载 DLL，也不执行应用。用待检 JAR 自己现算的摘要无法确认发布来源。

新构建的内置模式在 `System.load` 前还会回读临时库文件，核对长度与 SHA-256。替换外置 DLL 后，旧 JAR 仍要求原库的摘要。核验命令不会重写索引。详见[校验时机和兼容性](docs/TECHNICAL-SPEC.md#交付核验和加载前检查)。

## 配置文件

复制 [j2rust.example.properties](j2rust.example.properties) 后修改输入、输出和保护选项。文件使用 UTF-8 Java properties 格式，键名就是命令行选项去掉前缀 `--`。相对路径从配置文件的位置算起。Windows 路径可用 `C:/tools/rust/bin/rustc.exe` 的写法。

```properties
input=demo/SnakeGame.jar
output=out/SnakeGame-configured.jar
native-backend=rust
bytecode-profile=strong
flow-profile=strong
string-cipher=mixed
loader-bytecode-profile=strong
loader-flow-profile=strong
loader-string-cipher=mixed
jni-bridges=4
strict=false
```

命令行同名选项优先。例如单次构建可用 `--flow-profile balanced`，也可用 `--no-strict` 关闭配置中的严格模式。同一份构建配置可传给 `inspect`，它只使用检查相关的键。配置项名拼写错误或重复时，CLI 会显示对应文件和键名。

## 命令和帮助

```powershell
java -jar out\j2rust.jar --help
java -jar out\j2rust.jar help build
java -jar out\j2rust.jar emit-rust --help
```

| 选项 | 用途 |
| --- | --- |
| `--include` / `--exclude` | 用逗号分隔类名、`类#方法`、`类#方法(参数)返回值`或 `@包名/注解名`。支持 `*`、`?`。 |
| `--strict` / `--no-strict` | 设置遇到已选但无法转换的方法时是否中止。普通模式继续构建并在报告中给出原因。 |
| `--native-backend rust\|zig` | 默认 Rust，Zig 兼容后端可显式选择。Rust 的 JNI 辅助静态库也由 Zig 编译。 |
| `--native-output embedded\|direct\|external` | 默认 `embedded` 使用内置分片。选择 `direct` 在 JAR 内原样存放完整库，`external` 则使用外置目录。 |
| `--vm-coverage direct\|full\|partial` | `build` 默认使用双层 Rust VM，`emit-rust` 默认生成可读直编函数。带异常表的方法由 VM 执行。 |
| `--java-bridges allow\|reject` | `reject` 会在选中方法需要 JVM 链接桩或无法转换时中止。该模式默认关闭字符串预处理，可以显式选择 `--string-cipher mixed`。 |
| `--main-class auto\|CLASS` | `auto` 按清单找到并要求转换应用入口。完整类名可指定入口，并在构建时写入清单。 |
| `--pre-obfuscation full\|off` | 默认 `full`。`off` 关闭输入方法的全部字节码预混淆，Loader 按独立设置处理。 |
| `--bytecode-profile strong\|off\|LIST` | 默认 `strong` 开启全部 11 项，也可以指定逗号分隔的混淆项。 |
| `--loader-bytecode-profile`、`--loader-flow-profile`、`--loader-string-cipher` | 分别设置内置 Loader 的混淆项、控制流、字符串算法。默认依次为 `strong`、`strong`、`mixed`。 |
| `--flow-profile off\|balanced\|strong` | 默认 `strong`。增强档把兼容的跳边和 switch 分支汇入两层随机分派，并合并栈形状兼容的返回点。`balanced` 只对兼容的跳转做单层分派。 |
| `--string-cipher off\|xor\|aes\|chacha20\|mixed` | 默认 `mixed`，每段依次使用 AES-GCM、ChaCha20 和 XOR。可选单独算法。`chacha20` 单独使用时不提供认证标签。 |
| `--jni-bridges N` | 以类为单位继续划分模块，每组生成独立 JNI 桥，模块实际数量会受已选类及原有分组影响。 |
| `--loader-codec auto\|raw\|deflate` | 默认 `auto` 按分片选择较小的形式。也可以显式设为原样或 DEFLATE。 |
| `--targets` | 默认为 `host`。交叉编译传入目标列表，例如 `x86_64-windows-gnu,aarch64-linux-musl`。 |
| `--report` / `--work-dir` | 分别指定 JSON 报告和生成源码、动态库、日志的目录。 |

## 转换边界

### 一万方法与大批量编译

「编译环境」中的「每批方法数」可填 `4096`、`8192`、`16384`，填 `0` 取消方法数上限。默认使用跨包合并，单批 IR 预算由原来的 `1M` 增加到 `16M`。原有按包拆分仍可通过 `module-scope=package` 选择。同一类的 JNI 方法保留在一个库中，避免跨模块注册冲突。

```powershell
java -jar out/j2rust.jar build --input large.jar --output large-native.jar --module-methods 8192 --module-size 64M --module-scope global --jni-bridges 1
```

旧版本即使体积未达到预算，也会在包名变化时新建模块，包较多时每批可能只有几十个方法。新默认值合并多个包，进度显示当前批次、方法总数和完成数量，报告的 `compilation.modules` 列出每批的方法数、类数与估计 IR 体积。`module-methods` 和 `module-size` 都是分组目标，单个类超过目标时仍会整类编译。`jni-bridges` 是期望的最少桥接组数，将它设得较大会主动拆分批次。

批量设置只改变编译分组。前端不支持或被规则排除的方法仍会记录到报告，严格模式可阻止带跳过项的发布。可用 `python scripts/verify_bulk.py --backend rust` 运行跨 60 个包、12000 方法的回归。

### JVM 语法测试包

用 `java -Xverify:all -ea -jar demo/JvmSyntaxMatrix.jar` 运行多版本测试包。Java 8 执行基础用例，较新的 JVM 会继续执行对应版本的扩展。完整运行会打印 `JVM_MATRIX_OK`。检查转换范围可运行以下命令。

```powershell
java -jar out/j2rust.jar inspect --input demo/JvmSyntaxMatrix.jar --main-class auto --report out/matrix.json
```

接口默认方法、静态方法和私有方法可以保留原声明并委托给同包的 JNI 类。报告中的 `nativeOwner`、`nativeName` 和 `nativeDescriptor` 给出对应声明。接口类初始化、抽象方法、注解元素和 Java 8 接口中需要私有链接桩的代码仍由 JVM 处理。

### 字节码混淆

工作台顶部的“字节码混淆”页分为应用 JAR 和 Loader 两列。每一项都可分别开关。CLI 例如 `--bytecode-profile numbers,floats,arithmetic,locals --loader-bytecode-profile strong`。指定列表只影响下表中的项目，控制流和字符串另行设置。应用选项遵守 `--include` 和 `--exclude`，Loader 选项在打包时生效。

| 混淆项 | 执行的变换 | 报告字段 |
| --- | --- | --- |
| `numbers` | 用随机异或及加减表达式重建 int、long 常量 | `numbers` |
| `floats` | 编码 float、double 的原始位模式，运行时按位还原 | `floats` |
| `arithmetic` | 将 int 加减改写为混合布尔算术 | `arithmetic` |
| `bitwise` | 替换 AND、OR 和 XOR | `bitwise` |
| `increments` | 将 IINC 改写为带偏移的局部变量读写 | `increments` |
| `comparisons` | 改写有符号整数比较和零值判断 | `comparisons` |
| `switches` | 变换并重排 switch 分支键 | `switches` |
| `locals` | 置换单槽局部变量，保留参数和双槽值 | `localSlots` |
| `methods` | 打乱选中普通方法的排列顺序，保留字段顺序 | `shuffledMethods` |
| `names` | 改写局部变量表中的名称，保留反射参数名 | `localNames` |
| `debug` | 清除选中方法的行号，整类选中时同时清除源文件信息 | `debugEntries` |

若需要按源文件行号排错，请在该列关闭“调试信息清理”。依赖方法枚举顺序或局部变量调试名称的框架也可单独关闭相应选项。构建后用 `python scripts/verify_protection.py` 检查独立开关、组合字节码、分段字符串、混合密文篡改和实际原生 JAR。

### Grunt 来源的 Java 8 扩展混淆

以下十项参考 Grunt 的 `grunt-main/.../process/transformers/{antidebug,controlflow,encrypt}`，在 J2Rust 中使用 Java 8 和 ASM 逐项重写。上游版权归 Endoqa Inc. 所有，见 [Apache 2.0 许可证](libs/Grunt-LICENSE.txt)。构建产物保留 `META-INF/Grunt-LICENSE.txt`。本次没有引入 Grunt 的重命名、原生后端、Kotlin 编译器或运行库。

在工作台“字节码混淆”页下方勾选“扩展混淆 · 应用 JAR”，或在 properties 中设置 `transforms=ControlflowJump,NumberBasicEncrypt,StringArrayedEncrypt`。默认 `off` 保持已有构建设置。`all` 选择以下十项，按表中顺序执行，逗号列表的排列不影响顺序。已有 `bytecode-profile=strong` 继续控制原来的 11 项。

```powershell
# 单独输出字节码处理后的 JAR，不调用 Rust 或 Zig
java -jar out\j2rust.jar obfuscate --input demo\SnakeGame.jar --output out\SnakeGame-java.jar --transforms ControlflowJump,NumberBasicEncrypt,StringArrayedEncrypt

# 在原有 Java → native 流程前增加处理器
java -jar out\j2rust.jar inspect --input demo\SnakeGame.jar --transforms all
java -jar out\j2rust.jar build --input demo\SnakeGame.jar --output out\SnakeGame-all.jar --transforms all --targets host
```

| 处理器 | Java 8 实现 | 报告中的计数 |
| --- | --- | --- |
| `FlowIRRoundTrip` | 导入基本块、分支和异常边，按原顺序重建指令并校验，较小的 tableswitch 转成 lookupswitch | 往返方法数，字节可能相同 |
| `SSARoundTrip` | 对整数局部变量分配定义版本，前驱边并行复制块参数，展开 IINC | 重建方法数 |
| `ControlflowFlatteningSSA` | 对至少三个块的 SSA 图编码状态，随机排列块，使用 switch 分派 | 分派方法数 |
| `ControlflowFlattening` | 根据展开帧分组，跳转与 switch 经过随机状态表达式、分派器和无效状态块 | 重定向的目标数 |
| `ControlflowJump` | 给兼容分支加不透明条件，给异常处理器加保持栈顶异常的中继 | 中继数 |
| `ArithmeticSubstitute` | 替换整数加减、取负、位运算和 long 加减 | 替换指令数 |
| `NumberBasicEncrypt` | 对整数及浮点原始位模式进行随机异或和字节序变换 | 常量数 |
| `StringArrayedEncrypt` | 按类去重并分片编码 UTF-16 字符串，初始化数组，按下标读取并保留 intern 语义。支持常量参数全为字符串的 javac 拼接模板 | 替换的字面量位置数 |
| `RuntimeMaterial` | 在类初始化及构造器正常返回时更新两个状态分量，采样 JVM 调试参数并记录在私有字段中，业务返回值保持不变 | 初始化与构造器插入点数 |
| `AntiLLM` | 生成含中、英、日、西四种语言权利说明的 Markdown 索引、不可见注解、调试标记和载体类，保留已有 SourceDebugExtension。 | 标记的类和成员数 |

`inspect`、`build`、`emit-rust` 在原预混淆前运行选中的扩展，`--pre-obfuscation off` 会一并关闭扩展。独立命令 `obfuscate` 只执行指定扩展，必须提供非空选择。两种路径均使用 `--include` 和 `--exclude`，报告的 `transforms` 对象按处理器记录命中数。0 表示当前样本没有匹配点。建议先用小范围选择检查输出体积，再组合原有的强混淆。

- 扩展只处理应用基本版本，保留多版本 JAR 的 `META-INF/versions/`、Spring Boot 嵌套依赖和 Loader。使用 ASM 数据流验证，遇到验证或写回错误会中止。发布前仍需用目标 JVM 运行实际程序。
- SSA 限定在块入口空栈、整数局部变量写入、无异常处理表的有限规模方法，跳过构造器、switch、对象分配等情况。重建后会移除对应方法的局部变量和行号调试表。两项 SSA 同开时共用图，最终输出平坦化布局。普通平坦化与跳转处理依赖已有栈帧。
- `RuntimeMaterial` 和 `AntiLLM` 要求整类选中，前者跳过接口。字符串数组在部分选择和接口中使用同包辅助类，未改写字段 ConstantValue 和注解值。数字与字符串编码用于字节码混淆。该版没有移植上游的全部可调参数或插件系统。

在 Java 8 的 `java` 和 `javac` 位于 PATH 时，执行 `python scripts/verify_transforms.py` 检查各处理器的独立产物、GUI 开关和组合运行。增加 `--native` 会额外编译并运行本机原生产物。测试工件在 `build/verify-transforms/`。

### 入口和转换范围

默认会在报告的 `entrypoint` 中显示应用入口及其转换状态。若构建必须包含主入口，用 `--main-class auto`。它会将入口加入筛选范围，入口被排除或无法转换时会中止。Eclipse 导出的 JAR 保留原启动器，并处理 `Rsrc-Main-Class` 指向的应用类。

```powershell
java -jar out\j2rust.jar build --input demo\SnakeGame.jar --output out\SnakeGame-main.jar --main-class auto
```

指定且要求转换的主方法，其字符串字面量直接交给原生路径，不额外生成字面量 JVM 桩。同一方法内重复的普通符号调用会共用链接信息。独立的动态调用站点仍各自链接。

基本和引用数组的元素访问、基本数组创建、长度和部分本类字段及调用可直接走 JNI。数组与多维数组、record 合成方法、捕获 Lambda、方法引用、动态字符串拼接、动态常量和 VarHandle 访问模式有差分用例。需要 JVM 自行完成链接的指令会使用窄桥。构造器可提取符合条件的代码段，父类或同类构造调用及 JVM 要求留在初始化器中的 final 写入仍在原位置。

构造器可在调用 `super` 或 `this` 时更新 `int`、`long`、`float`、`double` 参数，例如 `super(value++)`。实例和静态初始化器可以先用局部变量或循环计算结果，再写入 `final` 字段。若多个字段计算依赖同一局部变量的当前值，前端会尝试从最后一次 `final` 写入之后继续转换。

支持 `assert` 及其断言状态检查。用 `java -ea` 开启断言，用 `java -da` 关闭。还支持 `MethodType.fromMethodDescriptorString`，以及 `MethodHandles` 提供的数组访问、参数绑定、参数重排和条件组合。通过 `Class` 读取资源、查询嵌套关系和密封类的允许子类时，调用保留在原类的 JVM 链接桩中，`--java-bridges reject` 会拒绝这些站点。

当前源码支持数组浅复制、`new int[m][n]`、`new String[m][n][]` 和 `Class.getName()`、`isArray()`、`getComponentType()` 等类型查询。依赖调用者上下文的反射和类加载操作仍可能使方法跳过，可在报告的 `skips[].reason` 中查看具体调用。

也可以转换 `java.lang.reflect.Array` 的数组创建和读写、`Modifier` 的修饰符判断，以及 `MethodType.methodType`、`changeReturnType`、`toMethodDescriptorString` 等签名操作。现代 JDK 的 `Class.isRecord()` 和 `Class.isSealed()` 等查询需要运行环境提供相应 API。

反射元数据查询覆盖泛型参数、通配符上下界、类型变量、运行时注解、方法参数和记录组件。可以使用 `MethodType` 增删参数、装箱和拆箱，用 `MethodHandle.bindTo` 与 `asType` 适配已有句柄，或用 `VarHandle` 查询变量类型、坐标和访问模式。调用者敏感的方法仍由前端单独判断。用 `inspect` 检查目标 JAR 时，可在报告中查看各方法的转换结果和跳过原因。

全 VM 模式先把方法变成 Rust 执行器可消费的业务指令，再把生成的 Rust 入口调度转换为独立的控制指令。第二层决定取指、执行、恢复异常和返回的路径。构建报告用 `vmLayers` 标出每个方法实际走的层数。

要求选中的方法不生成 Java 链接桥时，可用下面的方式构建。它只处理筛选出的目标方法，其他方法仍按输入包保留。

```powershell
java -jar out\j2rust.jar build --input demo\SnakeGame.jar --output out\SnakeGame-tuple.jar --include 'Tuple#getX' --java-bridges reject
```

打包时，ASM 注入 Loader 运行时类及每组独立的 JNI 桥。每次构建重新计算资源命名空间和分片名。Loader 校验并重组各编码分片，再交由 JVM 的标准加载入口处理。

- 默认报告位于 `<输出 JAR>.reports/frontend-skips.json`，可查各方法的 JVM 链接桩数量、跳过原因、初始化器保留指令数和常量池重建统计。
- `jvmOnly` 单列只调用无参 `this()` 或 `super()` 后直接返回的构造器。这些构造器保留在 JVM 中，不计入原生方法或跳过项。旧版 Eclipse 启动器的普通方法也会逐个检查。
- `preObfuscation` 与 `loaderObfuscation` 分别记录输入方法和生成的 Loader 模板。仅实际打包时才有 Loader 计数。`numbers`、`arithmetic`、`bitwise`、`increments`、`comparisons`、`switches` 统计各类指令，`localSlots` 统计换位的槽数。`jumps` 和 `dispatchers` 分别统计重定向跳边和生成的分派块。
- `mixedLiterals` 中的每个字符串同时计入 `aesLiterals`、`chachaLiterals` 和 `xorLiterals`，三项不能相加当作总量。`splitLiterals` 统计拆成多段的长字符串。转换范围是选中方法内的非空 `LDC`，字段常量、注解、资源和动态拼接配方可能仍含明文。Loader 自身的解码器避免递归加密。还原材料随程序一起交付，敏感密钥应保留在可信服务端。
- `preObfuscation.oversizedMethods` 统计预处理后可能超过 JVM 代码长度上限的方法。这些方法继续使用原始字节码参与转换，最终状态见 `methods` 和 `skips`。
- Rust 和 Zig 可通过 `--rustc` 与 `--zig` 指定。遇到链接失败时，在构建目录查看 `rustc.log` 和 `zig-support.log`。
- 受保护 JAR 运行时需要与 JNI 动态库匹配的 JVM 架构。用 `java -Xverify:all -jar ...` 验证实际入口。
- 输入已经签名时，先转换签名前的 JAR，然后对输出重新签名。

更多实现细节见 [技术规格](docs/TECHNICAL-SPEC.md)。
