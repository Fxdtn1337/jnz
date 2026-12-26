package dev.jnz.gui;

import dev.jnz.BuildConfig;
import dev.jnz.frontend.transform.Transform;
import dev.jnz.protect.BytecodePass;
import java.util.EnumMap;
import java.util.EnumSet;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FileDialog;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Scrollable;
import javax.swing.JTextField;
import javax.swing.border.EmptyBorder;

import static dev.jnz.gui.StudioStyle.*;
import static dev.jnz.gui.StudioStyle.ButtonKind.SECONDARY;

/** Presents shared compiler options and converts form edits to the same arguments as the CLI. */
final class WorkbenchForm extends JPanel implements Scrollable {
    private static final String[] INSPECT_KEYS = {"input", "include", "exclude", "report", "strict",
            "java-bridges", "transforms", "pre-obfuscation", "flow-profile", "bytecode-profile", "string-cipher", "main-class",
            "android-tools", "android-java", "android-api", "apk-mode", "work-dir"};
    private JComboBox<Choice> apkOptions;
    private final JComboBox<Choice> apkSignature = choices("apk-signature-check", "APK 签名校验", "signer", "校验签名证书", "off", "关闭");
    private final JComboBox<Choice> apkResources = choices("apk-resources", "APK 资源混淆", "rename", "混淆资源文件路径", "off", "关闭");
    private final JComboBox<Choice> moduleScope = choices("module-scope", "编译分组", "global", "跨包合并（大批量）", "package", "每个包单独分组");
    private final Map<String, JTextField> fields = new LinkedHashMap<>();
    private final JFrame frame;
    private final Consumer<String> notification;
    private final CardLayout pages = new CardLayout();
    private final List<JComponent> inputs = new ArrayList<>();
    private final JTextField config = field("config", "配置文件");
    private final JCheckBox strict = check("严格模式 · 跳过时终止构建", false);
    private final JCheckBox pre = check("启用应用 JAR 预混淆", true);
    private final JComboBox<Choice> vm = choices("vm-coverage", "VM 策略", "",
            "默认（全部 VM）", "direct", "直接编译", "full", "全部使用 VM", "partial", "按模式使用 VM");
    private final JComboBox<Choice> flow = choices("flow-profile", "控制流", "strong",
            "增强 · 双层分派", "balanced", "均衡", "off", "关闭");
    private final Map<Transform, JCheckBox> transforms = new EnumMap<>(Transform.class);
    private final Map<BytecodePass, JCheckBox> applicationPasses = new EnumMap<>(BytecodePass.class);
    private final Map<BytecodePass, JCheckBox> loaderPasses = new EnumMap<>(BytecodePass.class);
    private final JComboBox<Choice> loaderFlow = choices("loader-flow-profile", "Loader 控制流", "strong",
            "增强 · 双层分派", "balanced", "均衡", "off", "关闭");
    private final JComboBox<Choice> loaderCipher = choices("loader-string-cipher", "Loader 字符串", "mixed",
            "混合 · 三层", "chacha20", "ChaCha20", "aes", "AES-GCM", "xor", "XOR", "off", "关闭");
    private final JComboBox<Choice> cipher = choices("string-cipher", "字符串", "",
            "自动 · 默认混合", "mixed", "混合 · 三层",
            "chacha20", "ChaCha20", "aes", "AES-GCM", "xor", "XOR", "off", "关闭预处理");
    private final JComboBox<Choice> javaBridges = choices("java-bridges", "JVM 链接桥", "allow",
            "保留兼容性", "reject", "有桥则终止");
    private final JComboBox<Choice> loader = choices("loader-codec", "资源分片编码", "auto",
            "自动", "raw", "原样", "deflate", "DEFLATE");
    private final JComboBox<Choice> packaging = choices("native-output", "交付格式", "embedded",
            "单个 JAR · 内置分片", "direct", "直输 DLL", "external", "外置库 · JAR + 动态库目录");
    private final JComboBox<Choice> integrity = choices("integrity", "运行时完整性", "module",
            "原生模块（默认）", "jar", "原生模块和 JAR 条目");
    private final JComboBox<Choice> backend = choices("native-backend", "编译后端", "rust",
            "Rust", "zig", "Zig（兼容）");
    private final TargetPicker targets = new TargetPicker();
    private Map<String, String> loadedValues = Collections.emptyMap();
    private Path loadedConfig;

    WorkbenchForm(JFrame frame, Consumer<String> notification) {
        this.frame = frame;
        this.notification = notification;
        setOpaque(false);
        setLayout(pages);
        add(project(), "project");
        add(protection(), "protection");
        add(masks(), "masks");
        add(nativeOptions(), "native");
        strict.setName("strict");
        pre.setName("pre-obfuscation");
        Collections.addAll(inputs, config, strict, pre, vm, flow, loaderFlow, cipher, loaderCipher, backend, javaBridges, loader, packaging, integrity);
        packaging.addActionListener(event -> updateControlStates(true));
        vm.addActionListener(event -> updateControlStates(true));
        pre.addActionListener(event -> updateControlStates(true));
        updateControlStates(true);
    }

    void showPage(String page) {
        pages.show(this, page);
        revalidate();
    }

    private JPanel project() {
        JPanel form = form();
        JTextField input = text("input", "输入文件");
        JTextField output = text("output", "输出文件");
        JButton browseInput = browse(input, "选择 JAR 或 APK", FileDialog.LOAD, ".jar,.apk");
        JButton drop = new JarDropButton(browseInput, this::acceptInput, notification);
        inputs.add(drop);
        form.add(drop, constraints(0, 0, 3, 1));
        input.putClientProperty("hint", "选择或粘贴 .jar / .apk 路径");
        output.putClientProperty("hint", "默认在源文件旁生成 -native.jar / .apk");
        row(form, 1, "输入文件", input, browseInput);
        row(form, 2, "输出文件", output, browse(output, "选择输出文件", FileDialog.SAVE, ".jar,.apk"));
        row(form, 3, "交付格式", packaging, null);
        JTextField main = text("main-class", "主类入口");
        main.putClientProperty("hint", "auto 强制转换入口，Spring Boot 读取 Start-Class");
        row(form, 4, "主类入口", main, null);
        section(form, 5, "配置与报告");
        config.putClientProperty("hint", "可选 · UTF-8 properties");
        JButton configOpen = button("打开配置…", SECONDARY);
        configOpen.setName("browse-config");
        configOpen.addActionListener(event -> {
            File selected = choose("打开配置文件", FileDialog.LOAD, config.getText(), ".properties");
            if (selected != null) loadConfig(selected.toPath());
        });
        config.addActionListener(event -> {
            try {
                if (!config.getText().trim().isEmpty()) loadConfig(Paths.get(config.getText().trim()));
            } catch (RuntimeException error) {
                notification.accept("配置读取失败 · " + error.getMessage());
            }
        });
        row(form, 6, "配置文件", config, configOpen);
        JButton store = button("另存当前配置…", SECONDARY);
        store.setName("save-config");
        store.addActionListener(event -> saveConfig());
        inputs.add(store);
        GridBagConstraints actions = constraints(1, 9, 2, 0);
        actions.anchor = GridBagConstraints.LINE_START;
        actions.fill = GridBagConstraints.NONE;
        form.add(store, actions);
        JTextField report = text("report", "检查报告");
        report.putClientProperty("hint", "自动生成 frontend-skips.json");
        row(form, 7, "检查报告", report, browse(report, "选择报告路径", FileDialog.SAVE, ".json"));
        JTextField work = text("work-dir", "工作目录");
        JButton workButton = button("浏览…", SECONDARY);
        workButton.setName("browse-work-dir");
        workButton.addActionListener(event -> {
            File selected = DirectoryPicker.select(frame, work.getText().trim());
            if (selected != null) work.setText(selected.getAbsolutePath());
        });
        work.putClientProperty("hint", "生成源码与编译日志的位置");
        row(form, 8, "工作目录", work, workButton);
        return form;
    }

    private JPanel protection() {
        JPanel form = form();
        JTextField include = text("include", "包含模式");
        JTextField exclude = text("exclude", "排除模式");
        include.putClientProperty("hint", "默认包含所有类和方法");
        exclude.putClientProperty("hint", "排除的包、类或方法");
        row(form, 0, "包含模式", include, null);
        row(form, 1, "排除模式", exclude, null);
        note(form, 2, "例如 com/example/*#calc* 或 @com/example/Sensitive。多项用逗号分隔。");
        row(form, 3, "VM 策略", vm, null);
        JTextField vmInclude = text("vm-include", "VM 方法模式");
        row(form, 4, "VM 方法模式", vmInclude, null);
        note(form, 5, "含异常处理表的方法会自动使用 VM。");
        section(form, 6, "兼容性与校验");
        line(form, 7, strict);
        row(form, 8, "JVM 链接桥", javaBridges, null);
        row(form, 9, "运行时完整性", integrity, null);
        note(form, 10, "在“字节码混淆”页分别选择应用 JAR 和 Loader 的混淆项。");
        integrity.setToolTipText("JAR 条目校验需要从本地 JAR 启动。构建后再签名或修改资源会导致校验失败。");
        javaBridges.setToolTipText("有桥则终止会拒绝任何需要 JVM 链接桩的选中方法");
        return form;
    }

    private JPanel masks() {
        JPanel form = form();
        form.add(pre, constraints(0, 0, 3, 1));
        form.add(label("混淆项", 13, Font.BOLD, MUTED), constraints(0, 1, 1, 0));
        form.add(label("应用 JAR", 14, Font.BOLD, ACCENT), constraints(1, 1, 1, 1));
        form.add(label("Loader", 14, Font.BOLD, ACCENT), constraints(2, 1, 1, 1));
        int row = 2;
        for (BytecodePass pass : BytecodePass.values()) {
            JLabel title = label(pass.title, 13, Font.BOLD, INK);
            title.setToolTipText(pass.hint);
            form.add(title, constraints(0, row, 1, 0));
            form.add(passToggle(pass, applicationPasses, "app-", "应用 JAR"), constraints(1, row, 1, 1));
            form.add(passToggle(pass, loaderPasses, "loader-", "Loader"), constraints(2, row, 1, 1));
            row++;
        }
        form.add(label("控制流", 13, Font.BOLD, INK), constraints(0, row, 1, 0));
        form.add(flow, constraints(1, row, 1, 1));
        form.add(loaderFlow, constraints(2, row++, 1, 1));
        form.add(label("字符串", 13, Font.BOLD, INK), constraints(0, row, 1, 0));
        form.add(cipher, constraints(1, row, 1, 1));
        form.add(loaderCipher, constraints(2, row++, 1, 1));
        cipher.setToolTipText("自动模式默认使用混合加密，拒绝 JVM 链接桥时默认关闭应用字符串预处理。");
        loaderCipher.setToolTipText("Loader 字符串独立于应用 JAR 设置。");
        form.add(label("混合模式依次使用 AES-GCM、ChaCha20 和 XOR。", 12, Font.PLAIN, MUTED),
                constraints(0, row++, 3, 1));
        section(form, row++, "扩展混淆 · 应用 JAR");
        for (Transform pass : Transform.values()) {
            JCheckBox toggle = check(pass.title + "  ·  " + pass.name(), false);
            toggle.setName("transform-" + pass.name());
            transforms.put(pass, toggle);
            inputs.add(toggle);
            line(form, row++, toggle);
        }
        return form;
    }

    private JCheckBox passToggle(BytecodePass pass, Map<BytecodePass, JCheckBox> controls,
                                String prefix, String target) {
        JCheckBox toggle = check("开启", true);
        toggle.setName(prefix + pass.key);
        toggle.getAccessibleContext().setAccessibleName(target + " " + pass.title);
        toggle.setToolTipText(pass.hint);
        toggle.addItemListener(event -> toggle.setText(toggle.isSelected() ? "开启" : "关闭"));
        controls.put(pass, toggle);
        inputs.add(toggle);
        return toggle;
    }

    private static void loadPasses(Map<BytecodePass, JCheckBox> controls, String value) {
        EnumSet<BytecodePass> enabled = BytecodePass.parse(value);
        controls.forEach((pass, toggle) -> toggle.setSelected(enabled.contains(pass)));
    }

    private static String selectedPasses(Map<BytecodePass, JCheckBox> controls) {
        EnumSet<BytecodePass> enabled = EnumSet.noneOf(BytecodePass.class);
        controls.forEach((pass, toggle) -> {
            if (toggle.isSelected()) enabled.add(pass);
        });
        return BytecodePass.format(enabled);
    }

    private JPanel nativeOptions() {
        JPanel form = form();
        row(form, 0, "编译后端", backend, null);
        form.add(targets, constraints(0, 1, 3, 1));
        inputs.add(targets);
        form.add(label("可多选。使用 Rust 时需安装对应目标的标准库和链接器。", 12, Font.PLAIN, MUTED),
                constraints(0, 2, 3, 1));
        JTextField rustc = text("rustc", "Rust 编译器");
        rustc.putClientProperty("hint", "自动查找 rustc");
        row(form, 3, "Rust 编译器", rustc, browse(rustc, "选择 rustc", FileDialog.LOAD, ""));
        JTextField zig = text("zig", "Zig 程序");
        zig.putClientProperty("hint", "自动查找 Zig");
        row(form, 4, "Zig 程序", zig, browse(zig, "选择 Zig", FileDialog.LOAD, ""));
        row(form, 5, "Android NDK", text("android-ndk", "Android NDK 目录"), null);
        row(form, 6, "Android 工具", text("android-tools", "DEX 与签名工具目录"), null);
        row(form, 7, "Android Java", text("android-java", "Android 工具使用的 Java"), null);
        row(form, 8, "Android API", text("android-api", "Android native API"), null);
        JComboBox<Choice> apkMode = choices("apk-mode", "APK 处理方式", "both", "字节码与 native", "bytecode", "仅字节码", "native", "仅 native");
        row(form, 9, "APK 处理", apkMode, null);
        inputs.add(apkMode);
        apkOptions = apkMode;
        row(form, 10, "APK 签名校验", apkSignature, null);
        row(form, 11, "APK 资源混淆", apkResources, null);
        inputs.add(apkSignature); inputs.add(apkResources);
        section(form, 12, "模块分组");
        row(form, 13, "JNI 桥接组数", text("jni-bridges", "JNI 桥接组数"), null);
        row(form, 14, "每批方法数", text("module-methods", "每个编译模块的方法数目标"), null);
        row(form, 15, "编译分组", moduleScope, null); inputs.add(moduleScope);
        row(form, 16, "模块大小", text("module-size", "模块大小"), null);
        row(form, 17, "资源分片大小", text("shard-size", "资源分片大小"), null);
        row(form, 18, "资源分片编码", loader, null);
        note(form, 19, "默认每批 4096 个方法、跨包合并、16M IR。方法数填 0 可取消上限，包内整类不会拆分。");
        return form;
    }

    private static JPanel form() {
        JPanel wrap = new JPanel(new GridBagLayout());
        wrap.setBackground(PAPER);
        wrap.setBorder(new EmptyBorder(6, 19, 12, 19));
        // Keep the settings top-aligned when the viewport offers more room.
        GridBagConstraints end = constraints(0, 30, 3, 1);
        end.weighty = 1;
        JPanel filler = new JPanel();
        filler.setOpaque(false);
        wrap.add(filler, end);
        return wrap;
    }

    private static GridBagConstraints constraints(int x, int y, int width, double weight) {
        GridBagConstraints cell = new GridBagConstraints();
        cell.gridx = x;
        cell.gridy = y;
        cell.gridwidth = width;
        cell.weightx = weight;
        cell.anchor = GridBagConstraints.LINE_START;
        cell.fill = weight > 0 ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
        cell.insets = new Insets(5, 0, 5, x == 2 ? 0 : 11);
        return cell;
    }

    private void row(JPanel form, int y, String title, JComponent editor, JButton action) {
        JLabel caption = label(title, 13, Font.BOLD, INK);
        caption.setLabelFor(editor);
        // Align every row by reserving a stable label column, even in the compact view.
        caption.setPreferredSize(new java.awt.Dimension(Math.max(92, caption.getPreferredSize().width),
                caption.getPreferredSize().height));
        form.add(caption, constraints(0, y, 1, 0));
        form.add(editor, constraints(1, y, action == null ? 2 : 1, 1));
        if (action != null) {
            form.add(action, constraints(2, y, 1, 0));
            inputs.add(action);
        }
    }

    private static void section(JPanel form, int y, String name) {
        GridBagConstraints cell = constraints(0, y, 3, 1);
        cell.insets = new Insets(15, 0, 3, 0);
        form.add(label(name, 13, Font.BOLD, ACCENT), cell);
    }

    private static void note(JPanel form, int y, String name) {
        form.add(label("<html>" + name + "</html>", 12, Font.PLAIN, MUTED), constraints(1, y, 2, 1));
    }

    private static void line(JPanel form, int y, Component component) {
        form.add(component, constraints(1, y, 2, 1));
    }

    private JTextField text(String key, String accessibleName) {
        JTextField field = StudioStyle.field(key, accessibleName);
        if (key.equals("jni-bridges")) field.putClientProperty("hint", "默认 1，最多 256");
        if (key.equals("module-size")) field.putClientProperty("hint", "默认 16M，可写 64M / 128M");
        if (key.equals("shard-size")) field.putClientProperty("hint", "默认 1M");
        if (key.equals("module-methods")) field.putClientProperty("hint", "默认 4096，可填 8192 / 16384，0 不限");
        if (key.equals("vm-include")) field.putClientProperty("hint", "选择按模式使用 VM 后填写");
        fields.put(key, field);
        inputs.add(field);
        return field;
    }

    private static JComboBox<Choice> choices(String key, String accessibleName, String... values) {
        Choice[] list = new Choice[values.length / 2];
        for (int i = 0; i < list.length; i++) list[i] = new Choice(values[2 * i], values[2 * i + 1]);
        JComboBox<Choice> box = new JComboBox<>(list);
        box.setName(key);
        box.getAccessibleContext().setAccessibleName(accessibleName);
        combo(box);
        return box;
    }

    private static final class Choice {
        final String key;
        final String label;

        Choice(String key, String label) {
            this.key = key;
            this.label = label;
        }

        @Override public String toString() { return label; }
    }

    private static String key(JComboBox<Choice> box) {
        return ((Choice) box.getSelectedItem()).key;
    }

    private static void select(JComboBox<Choice> box, Map<String, String> values) {
        String wanted = values.get(box.getName());
        for (int i = 0; i < box.getItemCount(); i++) {
            if (box.getItemAt(i).key.equals(wanted)) {
                box.setSelectedIndex(i);
                return;
            }
        }
        box.setSelectedIndex(0);
    }

    private void acceptInput(File source) {
        String existing = value("output");
        Path previous = defaultOutput();
        fields.get("input").setText(source.getAbsolutePath());
        if (source.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
            select(backend, Collections.singletonMap("native-backend", "zig"));
            targets.select("host");
        }
        if (existing.isEmpty() || previous != null && previous.toString().equals(existing))
            fields.get("output").setText(defaultOutput().toString());
    }

    private JButton browse(JTextField field, String title, int mode, String suffix) {
        JButton picker = button("浏览…", SECONDARY);
        picker.setName("browse-" + field.getName());
        picker.getAccessibleContext().setAccessibleName(title);
        picker.addActionListener(event -> {
            boolean input = field == fields.get("input");
            boolean output = field == fields.get("output");
            String initial = field.getText().trim();
            Path derived = defaultOutput();
            if (output && initial.isEmpty() && derived != null) initial = derived.toString();
            File selected = choose(title, mode, initial, suffix);
            if (selected == null) return;
            if (input) acceptInput(selected);
            else field.setText(selected.getAbsolutePath());
        });
        return picker;
    }

    File choose(String title, int mode, String initial, String suffix) {
        // Java 8 on Windows may deliver a late FilePane focus event to JFileChooser.
        FileDialog dialog = new FileDialog(frame, title, mode);
        try {
            if (initial.isEmpty()) {
                dialog.setDirectory(System.getProperty("user.dir"));
            } else {
                File file = new File(initial).getAbsoluteFile();
                if (file.getParentFile() != null && file.getParentFile().isDirectory())
                    dialog.setDirectory(file.getParent());
                dialog.setFile(file.getName());
            }
            if (!suffix.isEmpty()) {
                dialog.setFilenameFilter((directory, name) -> Arrays.stream(suffix.split(","))
                        .anyMatch(ext -> name.toLowerCase(Locale.ROOT).endsWith(ext)));
            }
            dialog.setVisible(true);
            File[] selected = dialog.getFiles();
            return selected.length == 0 ? null : selected[0];
        } finally {
            dialog.dispose();
        }
    }

    private void loadConfig(Path file) {
        try {
            applyConfig(file.toAbsolutePath().normalize(), BuildConfig.read(file));
            notification.accept("已载入 " + file.getFileName());
        } catch (IOException | RuntimeException error) {
            notification.accept("配置读取失败 · " + error.getMessage());
        }
    }

    void applyConfig(Path file, Map<String, String> values) {
        targets.select(values.getOrDefault("targets", "host"));
        loadedConfig = file;
        config.setText(file.toString());
        for (Map.Entry<String, JTextField> entry : fields.entrySet())
            entry.getValue().setText(values.getOrDefault(entry.getKey(), ""));
        strict.setSelected(Boolean.parseBoolean(values.getOrDefault("strict", "false")));
        pre.setSelected(!"off".equals(values.get("pre-obfuscation")));
        select(vm, values);
        select(flow, values);
        EnumSet<Transform> selected = Transform.parse(values.getOrDefault("transforms", "off"));
        transforms.forEach((pass, toggle) -> toggle.setSelected(selected.contains(pass)));
        loadPasses(applicationPasses, values.getOrDefault("bytecode-profile", "strong"));
        loadPasses(loaderPasses, values.getOrDefault("loader-bytecode-profile", "strong"));
        select(loaderFlow, values);
        select(loaderCipher, values);
        select(cipher, values);
        select(backend, values);
        select(apkOptions, values);
        select(apkSignature, values); select(apkResources, values);
        select(moduleScope, values);
        select(javaBridges, values);
        select(loader, values);
        select(packaging, values);
        select(integrity, values);
        updateControlStates(true);
        loadedValues = options();
    }

    private void saveConfig() {
        if (targets.value().isEmpty()) {
            notification.accept("请在编译环境中至少选择一个目标平台");
            return;
        }
        String initial = config.getText().trim();
        if (initial.isEmpty()) initial = "j2rust.properties";
        File selected = choose("保存当前配置", FileDialog.SAVE, initial, ".properties");
        if (selected == null) return;
        Path path = selected.toPath().toAbsolutePath().normalize();
        Properties data = new Properties();
        data.putAll(options());
        // GUI paths are interpreted from the process directory, including when saved elsewhere.
        try {
            for (String key : new String[]{"input", "output", "report", "work-dir", "rustc", "zig", "android-ndk", "android-tools", "android-java"}) {
                String value = data.getProperty(key);
                if (value != null) data.setProperty(key, Paths.get(value).toAbsolutePath().normalize().toString());
            }
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                data.store(writer, "J2Rust");
            }
        } catch (IOException | RuntimeException error) {
            notification.accept("配置保存失败 · " + error.getMessage());
            return;
        }
        loadConfig(path);
    }

    private Map<String, String> options() {
        Map<String, String> result = new LinkedHashMap<>();
        for (String key : fields.keySet()) {
            String value = value(key);
            if (!value.isEmpty() && (!key.equals("vm-include") || key(vm).equals("partial"))) result.put(key, value);
        }
        result.put("strict", Boolean.toString(strict.isSelected()));
        result.put("pre-obfuscation", pre.isSelected() ? "full" : "off");
        result.put("flow-profile", key(flow));
        EnumSet<Transform> selected = EnumSet.noneOf(Transform.class);
        transforms.forEach((pass, toggle) -> { if (toggle.isSelected()) selected.add(pass); });
        result.put("transforms", Transform.format(selected));
        result.put("bytecode-profile", selectedPasses(applicationPasses));
        result.put("loader-bytecode-profile", selectedPasses(loaderPasses));
        result.put("loader-flow-profile", key(loaderFlow));
        result.put("loader-string-cipher", key(loaderCipher));
        if (!key(cipher).isEmpty()) result.put("string-cipher", key(cipher));
        result.put("java-bridges", key(javaBridges));
        result.put("loader-codec", key(loader));
        result.put("native-output", key(packaging));
        result.put("integrity", key(integrity));
        result.put("native-backend", key(backend));
        result.put("apk-mode", key(apkOptions));
        result.put("apk-signature-check", key(apkSignature));
        result.put("apk-resources", key(apkResources));
        result.put("module-scope", key(moduleScope));
        result.put("targets", targets.value());
        if (!key(vm).isEmpty()) result.put("vm-coverage", key(vm));
        return result;
    }

    private String value(String key) {
        JTextField field = fields.get(key);
        return field == null ? "" : field.getText().trim();
    }

    private Path defaultOutput() {
        String value = value("input");
        if (value.isEmpty()) return null;
        Path source = Paths.get(value).toAbsolutePath().normalize();
        if (source.getFileName() == null) return null;
        String name = source.getFileName().toString();
        boolean apk = name.toLowerCase(Locale.ROOT).endsWith(".apk");
        if (name.toLowerCase(Locale.ROOT).endsWith(".jar") || apk) name = name.substring(0, name.length() - 4);
        return source.resolveSibling(name + "-native" + (apk ? ".apk" : ".jar"));
    }

    Path pendingConfig() {
        String path = config.getText().trim();
        if (path.isEmpty()) return null;
        Path file = Paths.get(path).toAbsolutePath().normalize();
        return file.equals(loadedConfig) ? null : file;
    }

    Job prepare(boolean build) throws IOException {
        if (config.getText().trim().isEmpty()) {
            loadedConfig = null;
            loadedValues = Collections.emptyMap();
        }
        String source = value("input");
        if (source.isEmpty()) throw new IOException("请选择输入 JAR");
        if (build && targets.value().isEmpty()) throw new IOException("请在编译环境中至少选择一个目标平台");
        if (build && value("output").isEmpty()) fields.get("output").setText(defaultOutput().toString());
        Path output = build ? Paths.get(value("output")).toAbsolutePath().normalize() : null;
        Map<String, String> values = options();
        List<String> args = new ArrayList<>();
        args.add(build ? "build" : "inspect");
        // A config stays active while its loaded snapshot matches the current form. When edited,
        // pass the entire form so clearing an inherited path genuinely restores its default.
        if (loadedConfig != null && values.equals(loadedValues)) {
            args.add("--config");
            args.add(loadedConfig.toString());
        } else {
            if (build) {
                if ("partial".equals(values.get("vm-coverage")) && !values.containsKey("vm-include"))
                    throw new IOException("部分 VM 策略需要填写 VM 方法模式");
                for (Map.Entry<String, String> item : values.entrySet()) addOption(args, item.getKey(), item.getValue());
            } else {
                for (String key : INSPECT_KEYS) if (values.containsKey(key)) addOption(args, key, values.get(key));
            }
        }
        return new Job(args.toArray(new String[0]), output);
    }

    private static void addOption(List<String> args, String key, String value) {
        if (key.equals("strict")) {
            if (value.equals("true")) args.add("--strict");
        } else {
            args.add("--" + key + "=" + value);
        }
    }

    void setEditing(boolean enabled) {
        for (JComponent input : inputs) input.setEnabled(enabled);
        updateControlStates(enabled);
    }

    @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
    @Override public Dimension getPreferredSize() {
        for (Component page : getComponents()) if (page.isVisible()) return page.getPreferredSize();
        return super.getPreferredSize();
    }
    @Override public int getScrollableUnitIncrement(java.awt.Rectangle visible, int orientation, int direction) { return 25; }
    @Override public int getScrollableBlockIncrement(java.awt.Rectangle visible, int orientation, int direction) {
        return Math.max(25, visible.height - 30);
    }
    @Override public boolean getScrollableTracksViewportWidth() { return true; }
    @Override public boolean getScrollableTracksViewportHeight() {
        return getParent() != null && getParent().getHeight() >= getPreferredSize().height;
    }

    private void updateControlStates(boolean enabled) {
        fields.get("vm-include").setEnabled(enabled && key(vm).equals("partial"));
        boolean embedded = enabled && key(packaging).equals("embedded");
        loader.setEnabled(embedded);
        fields.get("shard-size").setEnabled(embedded);
        flow.setEnabled(enabled && pre.isSelected());
        for (JCheckBox pass : transforms.values()) pass.setEnabled(enabled && pre.isSelected());
        for (JCheckBox pass : applicationPasses.values()) pass.setEnabled(enabled && pre.isSelected());
        cipher.setEnabled(enabled && pre.isSelected());
    }

    static final class Job {
        final String[] args;
        final Path output;

        Job(String[] args, Path output) {
            this.args = args;
            this.output = output;
        }
    }
}
