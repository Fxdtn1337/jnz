package dev.jnz.gui;

import dev.jnz.BuildConfig;
import dev.jnz.CliInfo;
import dev.jnz.Main;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.FileDialog;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;

import static dev.jnz.gui.StudioStyle.*;
import static dev.jnz.gui.StudioStyle.ButtonKind.PRIMARY;
import static dev.jnz.gui.StudioStyle.ButtonKind.SECONDARY;

/** Desktop entry point. Compiler execution stays on a worker shared with the CLI. */
public final class Workbench {
    private static final int LOG_LIMIT = 65_536;
    private final JFrame frame = new JFrame("J2Rust · 转换工作台");
    private final JLabel pageTitle = label("", 22, Font.BOLD, INK);
    private final JLabel pageDetail = label("", 13, Font.PLAIN, MUTED);
    private final JLabel status = label("就绪", 13, Font.BOLD, INK);
    private final JLabel methodCount = label("—", 25, Font.BOLD, INK);
    private final JLabel initCount = label("—", 25, Font.BOLD, INK);
    private final JLabel skipCount = label("—", 25, Font.BOLD, INK);
    private final JLabel activity = label("", 12, Font.PLAIN, MUTED);
    private final JTextArea log = new JTextArea() {
        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (getDocument().getLength() == 0) {
                graphics.setColor(new Color(0x99adc8));
                graphics.setFont(type(13, Font.PLAIN));
                graphics.drawString("检查或构建后，日志会显示在这里。", 13, 22);
            }
        }
    };
    private final JButton inspect = button("检查方法", SECONDARY);
    private final JButton build = button("开始构建", PRIMARY);
    private final JButton report = button("打开报告", SECONDARY);
    private final JButton output = button("产物目录", SECONDARY);
    private final JProgressBar progress = new JProgressBar();
    private final WorkbenchForm form = new WorkbenchForm(frame, this::notice);
    private final BufferedImage brandMark = loadBrand();
    private boolean busy;
    private JobWorker inspection;
    private Path lastReport;
    private Path lastOutput;

    private Workbench() {
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (busy) notice("任务正在进行，请等待完成后关闭");
                else frame.dispose();
            }
        });
        if (brandMark != null) frame.setIconImages(Arrays.asList(brand(16), brand(32), brand(64)));

        JPanel shell = new JPanel(new BorderLayout());
        shell.setBackground(CANVAS);
        shell.add(toolbar(), BorderLayout.NORTH);
        JPanel desktop = new JPanel(new BorderLayout());
        desktop.setOpaque(false);
        desktop.add(workspace(), BorderLayout.CENTER);
        desktop.add(footer(), BorderLayout.SOUTH);
        shell.add(desktop, BorderLayout.CENTER);
        frame.setContentPane(shell);
        frame.getRootPane().setDefaultButton(build);
        Rectangle available = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        frame.setMinimumSize(new Dimension(Math.min(900, available.width), Math.min(585, available.height)));
        frame.setSize(Math.min(1180, available.width), Math.min(820, available.height));
        frame.setLocationRelativeTo(null);
    }

    public static void open() {
        Runnable launch = () -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); }
            catch (Exception ignored) { /* Native look and feel is optional. */ }
            UIManager.put("Label.font", type(14, Font.PLAIN));
            UIManager.put("ComboBox.font", type(14, Font.PLAIN));
            new Workbench().frame.setVisible(true);
        };
        if (SwingUtilities.isEventDispatchThread()) launch.run();
        else EventQueue.invokeLater(launch);
    }

    private JPanel toolbar() {
        JPanel bar = new JPanel(new BorderLayout(24, 0));
        bar.setBorder(new EmptyBorder(12, 23, 12, 23));
        bar.setBackground(RAIL);
        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brand.setOpaque(false);
        JLabel logo = label("JR", 16, Font.BOLD, INK);
        logo.setOpaque(true);
        logo.setBackground(PAPER);
        if (brandMark != null) {
            logo.setIcon(new ImageIcon(brand(40)));
            logo.setText("");
        }
        brand.add(logo);
        brand.add(label("J2Rust", 22, Font.BOLD, PAPER));
        brand.add(label("v" + CliInfo.VERSION, 12, Font.PLAIN, RAIL_TEXT));
        bar.add(brand, BorderLayout.WEST);

        JPanel tabs = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 0));
        tabs.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        installPage(tabs, group, "project", "项目文件", "选择源文件和交付格式，或载入已有配置。", Glyph.PROJECT, true);
        installPage(tabs, group, "protection", "转换规则", "按类、方法或注解限制转换范围。", Glyph.TRANSFORM, false);
        installPage(tabs, group, "masks", "字节码混淆", "分别设置应用方法和内置 Loader 的混淆方式。", Glyph.MASK, false);
        installPage(tabs, group, "native", "编译环境", "设置目标平台、工具链与模块分组。", Glyph.TARGET, false);
        bar.add(tabs, BorderLayout.CENTER);
        JButton help = button("帮助", ButtonKind.CONSOLE);
        help.setName("help");
        help.setIcon(Glyph.HELP);
        help.addActionListener(event -> showHelp());
        bar.add(help, BorderLayout.EAST);
        return bar;
    }

    private void installPage(JPanel tabs, ButtonGroup group, String key, String title, String detail,
                             Glyph icon, boolean selected) {
        JToggleButton item = navigation(title, icon);
        item.setName("section-" + key);
        group.add(item);
        tabs.add(item);
        item.addActionListener(event -> showPage(key, title, detail));
        if (selected) {
            item.setSelected(true);
            showPage(key, title, detail);
        }
    }

    private void showPage(String key, String title, String detail) {
        form.showPage(key);
        pageTitle.setText(title);
        pageDetail.setText(detail);
        form.scrollRectToVisible(new Rectangle(0, 0, 1, 1));
    }

    private JPanel header() {
        JPanel header = new JPanel(new BorderLayout(0, 4));
        header.setOpaque(false);
        header.setBorder(new EmptyBorder(18, 22, 8, 22));
        header.add(pageTitle, BorderLayout.NORTH);
        header.add(pageDetail, BorderLayout.SOUTH);
        return header;
    }

    private JPanel metric(String caption, JLabel value) {
        JPanel metric = new JPanel(new BorderLayout(0, 5));
        metric.setOpaque(false);
        metric.add(label(caption, 13, Font.PLAIN, MUTED), BorderLayout.NORTH);
        metric.add(value, BorderLayout.CENTER);
        return metric;
    }

    private JPanel summary() {
        JPanel summary = surface(PAPER, LINE);
        summary.setLayout(new BorderLayout(0, 16));
        summary.setBorder(new EmptyBorder(19, 20, 18, 16));
        summary.add(label("转换概览", 16, Font.BOLD, INK), BorderLayout.NORTH);
        JPanel counts = new JPanel(new java.awt.GridLayout(1, 3, 10, 0));
        counts.setOpaque(false);
        counts.add(metric("普通方法", methodCount));
        counts.add(metric("初始化片段", initCount));
        counts.add(metric("跳过项", skipCount));
        summary.add(counts, BorderLayout.CENTER);
        return summary;
    }

    private JPanel workspace() {
        JPanel editor = surface(PAPER, LINE);
        editor.setLayout(new BorderLayout());
        editor.add(header(), BorderLayout.NORTH);
        JScrollPane settings = new JScrollPane(form);
        settings.setBorder(new EmptyBorder(0, 3, 10, 3));
        settings.setOpaque(false);
        settings.getViewport().setBackground(PAPER);
        settings.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        settings.getVerticalScrollBar().setPreferredSize(new Dimension(9, 0));
        editor.add(settings, BorderLayout.CENTER);
        JPanel results = new JPanel(new BorderLayout(0, 16));
        results.setOpaque(false);
        results.add(summary(), BorderLayout.NORTH);
        results.add(terminal(), BorderLayout.CENTER);
        JPanel content = new JPanel(new BorderLayout(18, 0)) {
            @Override public void doLayout() {
                int width = Math.min(425, Math.max(300, (getWidth() - 48) / 3));
                if (results.getPreferredSize().width != width) results.setPreferredSize(new Dimension(width, 0));
                super.doLayout();
            }
        };
        content.setOpaque(false);
        content.setBorder(new EmptyBorder(20, 24, 18, 24));
        content.add(editor, BorderLayout.CENTER);
        content.add(results, BorderLayout.EAST);
        return content;
    }

    private JPanel terminal() {
        JPanel terminal = surface(CONSOLE, CONSOLE);
        terminal.setLayout(new BorderLayout());
        terminal.setBorder(new EmptyBorder(6, 6, 12, 6));

        JPanel heading = new JPanel(new BorderLayout());
        heading.setOpaque(false);
        heading.setBorder(new EmptyBorder(7, 13, 6, 9));
        heading.add(label("运行日志", 13, Font.BOLD, PAPER), BorderLayout.WEST);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        actions.setOpaque(false);
        JButton copy = button("复制", ButtonKind.CONSOLE);
        copy.setName("copy-log");
        copy.addActionListener(event -> {
            if (log.getText().isEmpty()) {
                notice("暂无日志可复制");
                return;
            }
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(log.getText()), null);
                notice("日志已复制");
            } catch (IllegalStateException error) {
                notice("剪贴板正在使用，请重试");
            }
        });
        JButton save = button("保存", ButtonKind.CONSOLE);
        save.setName("save-log");
        save.addActionListener(event -> saveLog());
        actions.add(copy);
        actions.add(save);
        heading.add(actions, BorderLayout.EAST);
        terminal.add(heading, BorderLayout.NORTH);

        log.setName("log");
        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(false);
        log.setFont(type(13, Font.PLAIN));
        log.setForeground(CONSOLE_TEXT);
        log.setCaretColor(CONSOLE_TEXT);
        log.setSelectedTextColor(PAPER);
        log.setSelectionColor(new Color(0x33588d));
        log.setBackground(CONSOLE);
        log.setBorder(new EmptyBorder(3, 13, 8, 10));
        log.getAccessibleContext().setAccessibleName("编译与检查日志");
        JScrollPane scroll = new JScrollPane(log);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(CONSOLE);
        scroll.getVerticalScrollBar().setPreferredSize(new Dimension(9, 0));
        terminal.add(scroll);
        return terminal;
    }

    private JPanel footer() {
        JPanel footer = new JPanel(new BorderLayout(10, 0));
        footer.setBackground(PAPER);
        footer.setBorder(new EmptyBorder(12, 24, 12, 24));
        JPanel state = new JPanel();
        state.setOpaque(false);
        state.setLayout(new BoxLayout(state, BoxLayout.Y_AXIS));
        status.setName("status");
        activity.setName("activity");
        state.add(status);
        state.add(Box.createVerticalStrut(4));
        state.add(activity);
        footer.add(state, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 7, 0));
        actions.setOpaque(false);
        output.setName("open-output");
        report.setName("open-report");
        inspect.setName("inspect");
        build.setName("build");
        output.setVisible(false);
        report.setVisible(false);
        output.addActionListener(event -> openPath(lastOutput == null ? null : lastOutput.getParent()));
        report.addActionListener(event -> openPath(lastReport));
        inspect.addActionListener(event -> {
            if (inspection == null) run(false);
            else inspection.requestStop();
        });
        build.addActionListener(event -> run(true));
        actions.add(output);
        actions.add(report);
        actions.add(inspect);
        actions.add(build);
        footer.add(actions, BorderLayout.EAST);
        progress.setBorderPainted(false);
        progress.setPreferredSize(new Dimension(1, 3));
        progress.setForeground(ACCENT);
        progress.setBackground(LINE);
        progress.setVisible(false);
        progress.getAccessibleContext().setAccessibleName("任务进行中");
        footer.add(progress, BorderLayout.SOUTH);
        return footer;
    }

    private void run(boolean compile) {
        if (busy) return;
        lastOutput = null;
        lastReport = null;
        output.setVisible(false);
        report.setVisible(false);
        methodCount.setText("—");
        initCount.setText("—");
        skipCount.setText("—");
        skipCount.setForeground(INK);
        log.setText("");
        Path pending;
        WorkbenchForm.Job job;
        try {
            pending = form.pendingConfig();
            job = pending == null ? form.prepare(compile) : null;
        } catch (Exception error) {
            failed(compile, error);
            return;
        }
        activity.setText("");
        activity.setToolTipText(null);
        status.setForeground(ACCENT);
        status.setText(compile ? "正在构建…" : "正在检查…");
        JobWorker worker = new JobWorker(compile, pending, job);
        if (!compile) inspection = worker;
        setBusy(true);
        if (!compile) worker.timer.start();
        worker.execute();
    }

    private void failed(boolean compile, Throwable error) {
        status.setText(compile ? "构建失败" : "检查失败");
        status.setForeground(ERROR);
        String message = error.getMessage() == null ? error.toString() : error.getMessage();
        notice(message);
        append("[错误] " + message + "\n");
    }

    private final class JobWorker extends SwingWorker<Void, String> implements Main.InspectionListener {
        private final boolean compile;
        private final Path pending;
        private WorkbenchForm.Job job;
        private Path publishedReport, publishedOutput;
        private volatile boolean stopping;
        private volatile boolean publishing;
        private volatile String phase = "读取配置";
        private volatile int position, total;
        private final long started = System.nanoTime();
        private final Timer timer = new Timer(150, event -> refresh());

        JobWorker(boolean compile, Path pending, WorkbenchForm.Job job) {
            this.compile = compile;
            this.pending = pending;
            this.job = job;
        }

        // Keep the worker busy until it has actually stopped and closed its resources.
        synchronized void requestStop() {
            if (publishing || isDone()) return;
            stopping = true;
            inspect.setEnabled(false);
            status.setText("正在取消检查…");
        }

        @Override public void progress(String stage, int index, int size) {
            if (stopping) throw new CancellationException();
            phase = stage;
            total = size;
            position = index;
        }

        private void refresh() {
            if (inspection != this) return;
            int size = total;
            int current = Math.min(position, size);
            progress.setIndeterminate(size == 0);
            if (size > 0) progress.setValue((int) (100L * current / size));
            long seconds = (System.nanoTime() - started) / 1_000_000_000L;
            activity.setText(phase + (size == 0 ? "" : "  " + current + " / " + size) + "  ·  " + seconds + " 秒");
            if (publishing) inspect.setEnabled(false);
        }

        @Override public synchronized void beforeReport() {
            progress("写入报告", 0, 0);
            publishing = true;
        }

        @Override public void reportPublished(Path file) {
            publishedReport = file;
        }

        @Override public void inspected(int methods, int parts, int skips) {
            progress("生成报告", 0, 0);
            SwingUtilities.invokeLater(() -> {
                if (stopping) return;
                methodCount.setText(Integer.toString(methods));
                initCount.setText(Integer.toString(parts));
                skipCount.setText(Integer.toString(skips));
                skipCount.setForeground(skips == 0 ? OK : new Color(0xb65a15));
            });
        }

        @Override protected Void doInBackground() throws Exception {
            if (pending != null) {
                Map<String, String> values = BuildConfig.read(pending);
                FutureTask<WorkbenchForm.Job> prepare = new FutureTask<>(() -> {
                    if (stopping) throw new CancellationException();
                    form.applyConfig(pending, values);
                    form.setEditing(false);
                    return form.prepare(compile);
                });
                SwingUtilities.invokeLater(prepare);
                job = prepare.get();
            }
            progress("读取输入", 0, 0);
            Main.execute(job.args, text -> publish(text), this);
            if (compile && Files.isRegularFile(job.output)) publishedOutput = job.output;
            return null;
        }

        @Override protected void process(List<String> lines) {
            int from = lines.size(), chars = 0;
            while (from > 0 && chars < LOG_LIMIT) chars += lines.get(--from).length() + 1;
            StringBuilder tail = new StringBuilder(Math.min(chars, LOG_LIMIT));
            for (int i = from; i < lines.size(); i++) {
                String text = lines.get(i);
                tail.append(text, Math.max(0, text.length() - LOG_LIMIT), text.length()).append('\n');
            }
            append(tail.toString());
        }

        @Override protected void done() {
            timer.stop();
            inspection = null;
            activity.setText("");
            try {
                get();
                status.setText(compile ? "构建完成" : "检查完成");
                status.setForeground(OK);
                lastOutput = publishedOutput;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                status.setText("任务已中断");
                status.setForeground(ERROR);
            } catch (ExecutionException error) {
                Throwable cause = error.getCause();
                if (cause instanceof ExecutionException) cause = cause.getCause();
                if (cause instanceof CancellationException || stopping) {
                    status.setText("检查已取消");
                    status.setForeground(MUTED);
                    methodCount.setText("—");
                    initCount.setText("—");
                    skipCount.setText("—");
                } else {
                    failed(compile, cause);
                }
            } finally {
                lastReport = publishedReport;
                setBusy(false);
            }
        }
    }

    private void setBusy(boolean active) {
        busy = active;
        progress.setVisible(active);
        progress.setIndeterminate(active);
        form.setEditing(!active);
        build.setEnabled(!active);
        inspect.setText(inspection == null ? "检查方法" : "取消检查");
        inspect.setEnabled(!active || inspection != null);
        output.setVisible(!active && lastOutput != null);
        report.setVisible(!active && lastReport != null);
    }

    private void append(String text) {
        int length = log.getDocument().getLength();
        boolean follow = log.getCaretPosition() == length;
        log.append(text);
        length = log.getDocument().getLength();
        if (length > LOG_LIMIT) log.replaceRange("", 0, length - LOG_LIMIT);
        if (follow) log.setCaretPosition(log.getDocument().getLength());
    }

    private void notice(String text) {
        String value = text == null || text.isEmpty() ? "操作未完成" : text;
        activity.setText(value.length() > 48 ? value.substring(0, 47) + "…" : value);
        activity.setToolTipText(value);
    }

    private void openPath(Path file) {
        if (file == null) return;
        try {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
                throw new IOException("系统未关联打开方式");
            Desktop.getDesktop().open(file.toFile());
        } catch (IOException | RuntimeException error) {
            notice("无法打开 " + file + " · " + error.getMessage());
        }
    }

    private void saveLog() {
        if (log.getText().isEmpty()) {
            notice("暂无日志可保存");
            return;
        }
        File selected = form.choose("保存运行日志", FileDialog.SAVE, "j2rust.log", ".log");
        if (selected == null) return;
        try {
            Files.write(selected.toPath(), log.getText().getBytes(StandardCharsets.UTF_8));
            notice("已保存 " + selected.getName());
        } catch (IOException error) {
            notice("日志保存失败 · " + error.getMessage());
        }
    }

    private void showHelp() {
        JDialog dialog = new JDialog(frame, "J2Rust 使用帮助", false);
        JPanel contents = new JPanel(new BorderLayout(0, 12));
        contents.setBackground(PAPER);
        contents.setBorder(new EmptyBorder(18, 20, 18, 20));
        contents.add(label("使用帮助", 22, Font.BOLD, INK), BorderLayout.NORTH);
        JTextArea help = new JTextArea(
                "1. 在项目页选择输入 JAR。输出留空时，工作台会在源文件旁生成 -native.jar。\n"
                + "2. 可先打开 .properties 配置，再修改需要覆盖的选项。只有另存时才会写入配置文件。\n"
                + "3. 在“编译环境”中点选一个或多个目标平台，默认选中本机。\n"
                + "选择“直输 DLL”会把每个模块的完整动态库原样写入 JAR，分片设置自动停用。\n"
                + "4. 外置模式需同时分发 JAR 和同名 .native 目录。\n"
                + "5. 使用检查方法生成报告。确认选择范围后点击开始构建。\n\n命令行用法\n");
        help.setEditable(false);
        help.setLineWrap(true);
        help.setWrapStyleWord(true);
        help.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        help.setForeground(INK);
        help.setBorder(new EmptyBorder(7, 7, 7, 7));
        try { Main.execute(new String[]{"--help"}, text -> help.append(text + "\n")); }
        catch (Exception error) { help.append(String.valueOf(error.getMessage())); }
        help.setCaretPosition(0);
        contents.add(new JScrollPane(help), BorderLayout.CENTER);
        JButton close = button("关闭", SECONDARY);
        close.addActionListener(event -> dialog.dispose());
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bottom.setOpaque(false);
        bottom.add(close);
        contents.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(contents);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setSize(Math.min(660, frame.getWidth()), Math.min(500, frame.getHeight()));
        dialog.setLocationRelativeTo(frame);
        dialog.setVisible(true);
    }

    private static BufferedImage loadBrand() {
        try (InputStream file = Workbench.class.getResourceAsStream("/dev/jnz/gui/logo.png")) {
            return file == null ? null : ImageIO.read(file);
        } catch (IOException error) {
            return null;
        }
    }

    private BufferedImage brand(int pixels) {
        BufferedImage scaled = new BufferedImage(pixels, pixels, BufferedImage.TYPE_INT_ARGB);
        Graphics2D canvas = scaled.createGraphics();
        canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        canvas.drawImage(brandMark, 0, 0, pixels, pixels, null);
        canvas.dispose();
        return scaled;
    }
}
