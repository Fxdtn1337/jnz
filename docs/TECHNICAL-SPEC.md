# J2Rust 技术规格

## 编译链路

`JAR → JVM 预混淆 → ASM / verifier → 槽位 IR → Rust 源码 → rustc 动态库 → JAR 资源块 → JVM 加载与逐类绑定`

| 目录                                              | 职责                                                                       |
|---------------------------------------------------|----------------------------------------------------------------------------|
| `src/main/java/dev/jnz/frontend/`                 | 检查 class 版本，按选择器和 ASM Analyzer 建立 IR，重写方法和类初始化入口。 |
| `src/main/java/dev/jnz/backend/`                  | 重排 VM 基本块、随机化指令、加密程序，生成 Rust 与兼容 Zig 后端源码。      |
| `src/main/resources/dev/jnz/backend/`             | Rust VM、辅助库的 ABI 桥接、JNI、认证，以及兼容 Zig 后端模板。             |
| `src/main/java/dev/jnz/pack/`、`runtime/`         | 资源切块和索引、平台选择、解包校验和 JVM 动态库绑定。                      |
| `src/main/java/dev/jnz/protect/`                  | 指令和局部槽变换、控制流分派及字面量编码。                                                   |
| `src/main/java/dev/jnz/gui/`、`dev/jnz/Main.java` | Swing 工作台、CLI、共同的执行入口。                                        |
| `examples/`、`tests/`                             | Java 8 运行样例和跨 JVM 验收。                                             |

### JVM 前端

初始化器切分使用 ASM `SourceInterpreter` 跟踪局部变量来源。对于每个候选片段，检查加载指令与 `IINC` 读取的值是否由前一片段写入。跨片段依赖会触发保守回退。构造器前缀只接受与原始 `int`、`long`、`float`、`double` 参数槽位和宽度一致的写回，调用辅助方法时重新读取参数。接收者重写和不兼容的参数槽复用仍会被拒绝。

输入 major 45 至 71 由 ASM 9.10.1 解析。版本字段高于 71 时以条目和版本号硬失败。旧版 class 逐方法检查，写入 JNI 绑定时将 major 45–48 提升到 49，以支持绑定代码中的类字面量。只有无参构造委托和返回的构造器在报告的 `jvmOnly` 中单列。无法解析的 class 或无法降低的方法生成诊断。对带 `Multi-Release: true` 的 JAR，基线和每份有效覆盖 class 独立分配绑定 ID。类名、方法名和描述符按原值匹配，JNI 元数据使用 Modified UTF-8。重写可安全处理的 class 时重建常量池。未知属性或结构相同但原索引不同的动态常量会使前端保留原池。

预混淆可将被选中的非空字符串字面量改写为动态调用站点。JVM 在首次执行时还原并驻留字符串，Java 5 和 6 class 使用静态还原桩。`string-cipher` 支持 `mixed`、`chacha20`、`aes`、`xor` 和 `off`。每 24000 个 UTF-16 码元独立编码，长字符串按顺序拼接并重新驻留。默认 `mixed` 先产生带有独立 AES-128 密钥、96 位 nonce、128 位认证标签的 GCM 记录，再用随机 256 位密钥和 96 位 nonce 执行 ChaCha20，最后对整个记录施加逐字节 XOR 掩码。编码材料随应用分发。单独的 `chacha20` 模式只做流加密与记录掩码，不做 GCM 校验。构建端使用已有 Bouncy Castle，运行时内置 Java 8 兼容的 20 轮实现，块计数从 1 开始。

`bytecode-profile=strong` 在分派前改写 int/long 常量、float/double 原始位模式、int 加减与按位逻辑、IINC、整数条件比较和 switch 键。整数比较使用模运算中的奇数乘法或同时取反并交换操作数，保留有符号边界。switch 键做可逆变换后重新按有符号顺序排列。局部槽置换固定参数区和双槽值占用的位置，更新所有相关指令、栈图帧、局部变量表和局部变量类型注解。方法重排限定于已选普通方法占用的位置。局部变量改名保留 MethodParameters，调试信息清理仅在整类被选中时移除 SourceFile 和 SourceDebugExtension。关闭该选项不影响独立的字符串和分派设置。也可仅启用逗号分隔列表中的混淆项。

均衡档把栈为空且帧兼容的无条件与条件跳边汇入共享 `lookupswitch` 分派。增强档还处理满足相同条件的 switch 分支，第一层按掩码与奇数乘法选择中继，中继通过另一套随机状态键进入第二层分派。增强档先分析返回点的操作数栈，将至少两个栈中只剩返回值或空栈的兼容返回点改为跳转到公共出口，计数见 `sharedReturns`。旧式子程序和初始化器不参与该步骤。改写后按方法估算最大字节数。估算超过 65535 时恢复该方法的原始字节码并累加 `preObfuscation.oversizedMethods`。遇到影响常量池重建的未知属性或整类写出失败时保留原 class 交给前端诊断。

```text
for entry in sorted_class_entries:
    check_class_header_and_version(entry)
    for method in entry.methods_matching(include, exclude):
        verify_with_asm_frames(method)
        if supported(method):
            lower_to_slot_ir(method)
        else:
            report(entry, method.name, method.descriptor, reason)
    if any_selected_method_lowered:
        prepend_or_create_clinit_bind(owner_class, first_method_id)
        set_native_and_remove_code_for_lowered_methods()
if strict and any_skip:
    abort_without_replacing_output()
```

方法 IR 包含全局方法 ID、该 class 条目独立分配的随机绑定 ID、原条目、owner、名称、描述符、static 标记、最大局部槽数、最大栈槽数，及固定三元组序列 `(opcode, operand_a, operand_b)`。桥接组从 0 起连续编号，类路由将绑定 ID 映射到所属组。宽常量按低 32 位在前编码。局部变量槽遵循 JVM 的 `long` 和 `double` 双槽规则，VM 操作数栈每个值用一个 `u64`。

栈置换在前端读取 ASM 帧的类型宽度。`POP2`、`SWAP`、`DUP_X1`、`DUP_X2`、`DUP2`、`DUP2_X1` 和 `DUP2_X2` 各占一条 IR，操作数记录栈顶值的个数和需跨过的值数。Rust 与 Zig 在帧的栈区直接完成置换。不可达位置保留一条 `NOP`，分支目标和异常边界按新指令序列计算。

整型 switch 只计算一次选择键。超过四个分支时按有符号键值二分，每个叶子最多比较四个键，未匹配时转入原默认分支。

共享链接器按调用类、操作码、目标类型、名称和描述符缓存成功解析的句柄。`NEW` 在每次进入原生方法后首次执行该站点时重新检查类初始化。JNI 运行时类引用和方法 ID 在当前原生调用中复用。多维数组按指令指定的维度创建，剩余维度保留为元素类型。一次分配 255 维时保留 JVM 链接桩。

对象引用使用对应调用线程的 JNI 句柄。基本数组创建、数组元素访问、长度、字符串字面量和可验证的本类字段或调用有 JNI 原生路径。普通跨类符号使用原类初始化时传入的 `MethodHandles.Lookup` 解析，符号和描述符保存在认证加密的原生链接表。输入已有的自定义动态调用、动态常量及部分 JVM 指令通过原类中的短链接桩执行。Rust 直编函数或 VM 处理分支、运算、循环和栈状态。局部 JNI 结果提升到外层本地引用帧，解释器定期释放已离开局部槽和栈的引用。指定 `--java-bridges reject` 时，有 JVM 链接桩或未转换的选中方法会使构建失败。

参考的本地 JNIC C 生成路径包括 `LocalVariablesGenerator` 的 JNI 参数槽、`NativeInitializerVisitor` 的初始化绑定以及 `NativeRegistrationGenerator` 的表注册。这里由 Rust 或 Zig thunk 封装同一类 JNI ABI。`NEW` 在原 PC 通过类字面量和 JNI 分配对象，对应 `invokespecial <init>` 调用构造器。构造器的 JVM 必要操作留在原方法。VM 按原异常表顺序选择处理器，使用原 Throwable 对象，未匹配时抛回 JVM。同步块由 JNI monitor 维护，解释器跟踪仍持有的锁并在异常终止时清理。

外置模式使用独立的 `JNE1` 模块索引，记录字节数和完整 SHA-256。动态库按平台、组号和摘要前缀命名，先写完库文件再发布 JAR。加载器通过类的代码来源定位 JAR，Eclipse 资源启动器下通过系统类加载器定位对应类所在的外层 JAR。长度或摘要不符会终止本次加载。构建报告的 `nativeOutput` 和 `externalLibraries` 分别记录交付格式和外置文件清单。

### Rust 后端

每组输出 `module.rs`、`vm.rs`、`control.rs`、`bridge.zig` 和关联的认证数据。直编模式在 `module.rs` 中为选中的方法生成 Rust JNI thunk 和独立的 Rust 基本块执行函数。全 VM 模式由 `vm.rs` 执行业务指令。生成器再把 Rust 入口的取指、执行、继续、异常恢复和返回编成一组独立控制指令，由 `control.rs` 解释。控制程序按方法置换状态位置和操作码并掩码状态字。Zig 编译 JNI 调用、对象操作、异常路由和认证静态组件。最后由 `rustc --crate-type=cdylib` 链接 Rust 模块与辅助静态组件。目标机无需编译器。

`emit-rust` 保留每组的生成源码与数据，在外部 JSON 中记录原 class、方法、描述符与生成 ID。`build` 使用同一生成器并保存 `rustc-version.log` 和 `rustc.log`。目标标准库由开发机提供，编译器本身不启动依赖解析。

### VM 格式与兼容 Zig 后端

全 VM 模式在入口、跳转目标、终止指令、异常表边界及处理器入口切分基本块。重排后复原分支目标和落空边，将原保护区间拆成物理区间并保持捕获优先顺序。重叠保护区的拆分增长超出预算时，该方法保留块布局并继续走 VM。Rust 和 Zig 都在解码后检查分支目标与异常区间边界。直编和部分模式中，带异常处理表的方法也进入 VM。

| 字段       | 编码                                                                                                                                                                                                           |
|------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| VM 指令    | 密封内容起始为 `u64 LE` 方法种子。接着每条指令有 1 字节操作码和两个 `u32 LE` 操作数，按方法种子与物理 PC 进行掩码。 |
| 操作码     | 各库独立生成 256 项置换。两个 256 字节表保存置换掩码与被掩码值，执行器恢复指令后再分派。 |
| 程序资料   | 12 字节 nonce、等长 ChaCha20-Poly1305 密文、16 字节认证标签。256 位随机库密钥。                                                                                                                                |
| nonce      | 随机 8 字节库前缀加 `u32 LE method_id`。名称表同格式，将前缀首字节异或 `0x80`，末尾使用 class ID。                                                                                                             |
| 程序 AAD   | 顺序拼接 `method_id`、局部槽数和栈容量，每项为 `u32 LE`。                                                                                                                                                      |
| 名称表 AAD | 顺序拼接 `class_id` 和方法数量，每项为 `u32 LE`。明文是按 JNI 表顺序排列的两个 NUL 终止 Modified UTF-8 字符串。                                                                                                |
| 符号调用表 | 4 字节 `u32 LE` 数量和每项 4 字节表内偏移，后接 NUL 终止 owner。各项保存 NUL 终止名称和描述符、`u8` 操作类型、`u8` 参数数量、`u8` 返回类型及参数类型。nonce 前缀首字节异或 `0x40`，AAD 是 `u32 LE method_id`。 |
| 异常处理表 | 每项 4 个 `u32 LE`，分别为起始 PC、排除的结束 PC、目标 PC、catch 类型的符号调用索引。全匹配类型以 `0xffffffff` 表示。nonce 前缀首字节异或 `0x20`，AAD 是 `u32 LE method_id`。                                  |

解释器逐调用认证解密，返回或失败时擦除解密后的缓冲区、栈和局部槽。每个库独立生成 opcode、密钥和方法布局。Zig 编译使用 `build-lib -dynamic -O ReleaseSafe -fPIC -fstrip`。内置 `build.zig` 应在编译器输出的模块目录内与 `module.zig` 一起使用。

支持 Windows GNU、Linux GNU、Linux musl 和 macOS，每个平台均提供 `x86_64` 和 `aarch64` triple。另提供 Android 的 `aarch64-linux-android`、`arm-linux-androideabi`、`x86_64-linux-android` 和 `x86-linux-android`。Android 通过本地 NDK 链接 Bionic libc，ELF 最大页面与公共页面参数均为 16384。Linux 运行时以标准 musl 加载器路径为默认判断依据，可用 `-Djnz.linux.abi=gnu` 或 `musl` 显式选择。

APK 入口读取二进制 XML 中的包名与最低 SDK，对每个根目录 `classes*.dex` 运行 dex2jar，合并类后执行现有字节码和 native 流程。自定义字符串引导调用在写入 D8 前降为静态解码调用。D8 根据原最低 SDK 输出 DEX，资源原样重打包。生成的模块目录移动到 `assets/META-INF/jnz/`，Loader 提供对应资源查找路径。APK 使用模块校验，修改后的 DEX 不使用原 JAR 条目摘要。构建报告包含原 DEX 数、类数、目标列表、输出摘要、签名状态与未验证的设备执行状态。native 模式最低 SDK 为 26。

Android SO 另以摘要命名存入标准 `lib/<ABI>/libjnz_<digest>.so`，Loader 校验该 ZIP 资源后使用 `System.loadLibrary`，避免依赖应用临时目录。APK 中未压缩 SO 的数据偏移对齐 16384，资源表对齐 4。签名器在 ZIP 整理完成后执行，输出由 apksig 再次验证，并将当前证书 SHA-256 与注入值比较。

`apk-signature-check=signer` 在 Application.onCreate 之前注入证书比较。默认 Application 通过二进制 XML 字符串池和 resource map 更新为生成的类，自定义 Application 保留类名。运行时使用公共 Context/PackageManager API，API 28+ 获取当前 APK 签名者，较早版本使用 signatures 字段，当前只接受一个当前签名者。

`apk-resources=rename` 仅改写资源表全局字符串池中实际对应 ZIP 文件的 res 路径，通过等长替换保持各块偏移不变，清除字符串池排序标志。条目名称同步更新，字节码中的完全相等字符串也随之替换，资源 ID 和键名不变。映射仅写入旁路报告。

### 模块资源

同一 Java 包中的类按 IR 字节量估计分入独立模块。`--jni-bridges` 可以继续按类切分分组。每组含实际转换的方法和独立的 JNI 桥。每个目标 triple 单独编译，每个库再按 `--shard-size` 分块。打包端与 Loader 使用同样的种子计算 `META-INF/jnz/<namespace>/`。其中的 `<triple>/<group>/index.bin` 描述一个模块。

| 偏移 | 二进制字段                   |
|------|------------------------------|
| 0    | 4 字节 `JNZ2`                |
| 4    | 4 字节 `u32 BE` 分块数       |
| 8    | 8 字节 `u64 BE` 拼接后的长度 |
| 16   | 32 字节完整动态库的 SHA-256  |
| 48   | 32 字节存储帧流的 SHA-256    |

存储帧流按块号顺序连接每个完整 `.part` 的原始内容，包含帧头。分块文件名由目标平台、组号与块号运算得出。每个文件以固定 49 字节帧头开始。

| 偏移 | 帧字段                                                            |
|------|-------------------------------------------------------------------|
| 0    | 4 字节 `JNF1`                                                     |
| 4    | 1 字节编解码编号。0 为原始字节，1 为单个 zlib 包装的 DEFLATE 流。 |
| 5    | 4 字节 `u32 BE` 逻辑块号，从 0 开始                               |
| 9    | 4 字节 `u32 BE` 解码长度                                          |
| 13   | 4 字节 `u32 BE` 帧体存储长度                                      |
| 17   | 32 字节解码分片 SHA-256                                           |
| 49   | 与帧头声明等长的帧体                                              |

`--loader-codec auto` 在单块压缩能缩小时保存 DEFLATE，否则保存原始字节。`raw` 和 `deflate` 固定使用一种编解码。解码块限 64 MiB，存储体限 65 MiB。Loader 使用固定缓冲流式解码并拒绝重复块号、错误长度、字典以及 zlib 尾随数据。只有认证目录、认证索引、各块摘要、完整帧流摘要和动态库摘要均通过后，Loader 才调用 `System.load`。JNI 通过 `RegisterNatives` 为指定 class 安装对应的方法表。

| 资源                         | 作用与格式                                                                                                              |
|------------------------------|-------------------------------------------------------------------------------------------------------------------------|
| `catalog.bin`                | 4 字节魔数 `JNC2`、4 字节大端记录数。每条含 `writeUTF` 相对路径及 32 字节 SHA-256。目录摘要写入运行时类，加载后先校验。 |
| `classes/<class_id>`         | 4 字节大端 group ID 加 `writeUTF` 原类二进制名称。                                                                      |
| `groups/<group_id>`          | 4 字节大端种子加 `writeUTF` 路由，解码后得到 JNI 类与注册方法名。                                                       |
| `<triple>/<group>/index.bin` | 模块长度、分块数量、存储帧流摘要与完整模块摘要。                                                                        |

运行时校验路由和索引时使用已校验的目录。ASM 按模板列表注入运行时类及各组的 JNI 声明类，后者各包含一个注册入口。类名与成员名在打包时生成，默认移除行号和源文件信息。Loader 默认开启全部 11 项混淆和增强分派，除字符串解码器自身外的非空字符串加载改用混合记录和常量调用站点。可用 `loader-bytecode-profile`、`loader-flow-profile` 和 `loader-string-cipher` 分别覆盖。JNI 组路由也使用混合记录，独立于模板的字面量计数。资源处理、平台识别、分片解码、校验装载、对象绑定和字面量恢复由不同部件负责。

### 交付核验和加载前检查

直输模式使用 `JND1` 索引，后接 8 字节大端文件长度和 32 字节 SHA-256。完整库位于索引同目录的 `module.dll`、`module.so` 或 `module.dylib`，采用 ZIP STORED 存储。运行时和离线核验都直接按流读取该条目。运行时写入临时文件，离线核验只计算长度与摘要。

| 检查 | 触发时机与失败条件 | 开销与兼容性 |
|---|---|---|
| `verify --input FILE --sha256 HEX` | 手动执行。要求独立保存的 64 位十六进制 SHA-256。整包摘要不同、模块目录缺失或不唯一、元数据摘要不同、内置分片、直存库或外置库缺失或校验失败都会中止。 | 顺序读取一次 JAR，再核验所有平台的目录、元数据和库。核验内置模块时只读取数据流。支持 JNC2 目录及 JNE1、JND1、JNZ2 索引。 |
| 加载器的目录和路由检查 | 首次使用时核对目录摘要，绑定类、解析组和模块时核对对应元数据。缺失、越界、格式或摘要异常时停止绑定。 | 每个定义类加载器缓存目录。目录上限 16 MiB，单条元数据上限 128 KiB。 |
| 内置模块分片 | 当前平台首次绑定某组时，依次处理该组全部分片。帧序号、长度、解码、单块摘要、完整帧流摘要或模块摘要错误都会中止。 | 按组加载。RAW 和 DEFLATE 分别为原始存储和压缩，均不提供 DLL 加密。需要可写、允许系统加载动态库的临时目录和足够的完整库文件空间。 |
| 加载前文件复核 | 内置库写完关闭后回读，外置库直接读取。两者均在调用 `System.load` 前检查普通文件、长度和 SHA-256。失败时停止加载，并尝试清理失败的临时文件，保留外置原件。 | 内置模式每组增加一次完整文件读取及散列，读取缓冲区为 64 KiB。外置模式沿用一次读取。最终文件不能是符号链接，文件系统需支持 `NOFOLLOW_LINKS`。已加载组的后续 JNI 调用不重复读文件。 |

运行时校验只应用于带有相应加载器的新产物。旧产物可直接使用独立的 `verify` 命令。它与加载器共用分片解码、长度和摘要检查，按索引顺序读取每组分片，丢弃已参与摘要计算的解码数据。该命令不验证 JNI 行为、签名证书链或未列入索引的额外外置文件。

目录根摘要与加载器一起分发。只靠包内摘要无法确认整个 JAR 的发布者身份。验包期间应保持文件稳定，校验和按路径加载之间仍有时间间隔。这里没有持续监视内存，也不检测调试器、注入、Hook、虚拟机或沙箱。

可用 `python scripts/verify_integrity.py --compiler out/j2rust.jar` 在本机离线复测，重复传入 `--java PATH` 可追加 JVM。脚本为每次测试新建 `out/verification/integrity/run-*/`，保存每步日志和 `results.json`。

## 工程范围

- 当前转换覆盖基本类型、引用、数组、类型检查、动态调用站点与动态常量、对象分配、异常处理、同步块和已验收的 record 合成方法。部分初始化器可把满足控制流闭合与数据边界条件的区域提取到 native，原方法保留必要的 `this/super` 调用和 final 字段写入。构造前缀中连续的基本类型局部槽可作为附加参数传入辅助方法。
- 接口方法保留原始分派和访问标记，JNI 声明位于同包的辅助类。实例接收者占第一个参数位置，符号解析使用原接口的 `Lookup`。多版本 JAR 中，辅助类和原接口位于相同的版本目录。Java 8 接口中需要私有 JVM 链接桩的方法继续保留原实现。
- JAR 使用显式二进制资源与 JVM 标准加载。库镜像分块具有长度和散列验证，VM 程序与 JNI 名称表具有 AEAD 验证。VM 密钥驻留于对应客户机库中。
- Gradle Wrapper 使用实际离线可用的 7.6.4。本项目 `libs/` 固定离线依赖。版本范围的前端验收使用人工设置主版本的基本类型样例。真实 Java 7 SnakeGame 的验证由 `tests/verify_snake.py` 执行，其他实际 `javac` 和 JVM 的验证范围由 `out/verification/latest.json` 记录。
