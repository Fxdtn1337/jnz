package dev.jnz.gui;

import dev.jnz.backend.NativeCompiler;
import dev.jnz.runtime.Bootstrap;
import dev.jnz.runtime.PlatformTarget;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import javax.swing.border.EmptyBorder;

import static dev.jnz.gui.StudioStyle.*;

/** Shows concrete targets while retaining the portable host alias from a loaded configuration. */
final class TargetPicker extends JPanel {
    private final Map<String, JToggleButton> buttons = new LinkedHashMap<>();
    private final JLabel count = label("", 12, Font.PLAIN, MUTED);
    private final JButton local = button("仅本机", ButtonKind.SECONDARY);
    private final JButton all = button("全选", ButtonKind.SECONDARY);
    private final String host;
    private String original;

    TargetPicker() {
        super(new BorderLayout(0, 8));
        setOpaque(false);
        setName("targets");
        String detected;
        try {
            detected = Bootstrap.hostTarget();
        } catch (IllegalStateException unsupported) {
            detected = null;
            local.setToolTipText(unsupported.getMessage());
        }
        host = detected;
        JPanel header = new JPanel(new BorderLayout(10, 0));
        header.setOpaque(false);
        header.add(label("目标平台", 13, Font.BOLD, INK), BorderLayout.WEST);
        header.add(count, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.setOpaque(false);
        local.setName("targets-host");
        all.setName("targets-all");
        local.setBorder(new EmptyBorder(5, 11, 5, 11));
        all.setBorder(new EmptyBorder(5, 11, 5, 11));
        local.addActionListener(event -> select("host"));
        all.addActionListener(event -> select(String.join(",", buttons.keySet())));
        actions.add(local);
        actions.add(all);
        header.add(actions, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        JPanel grid = new JPanel(new GridLayout(0, 2, 10, 7));
        grid.setOpaque(false);
        for (String target : NativeCompiler.supportedTargets()) {
            JToggleButton option = option(target);
            buttons.put(target, option);
            grid.add(option);
        }
        add(grid, BorderLayout.CENTER);
        if (host != null) select("host");
        else updateCount();
        local.setEnabled(host != null);
    }

    private static String title(String target) {
        if (PlatformTarget.ANDROID.contains(target)) return "Android · " + PlatformTarget.androidAbi(target);
        int separator = target.indexOf('-');
        String arch = target.startsWith("x86_64-") ? "x64" : "ARM64";
        switch (target.substring(separator + 1)) {
            case "windows-gnu": return "Windows " + arch;
            case "linux-gnu": return "Linux GNU · " + arch;
            case "linux-musl": return "Linux musl · " + arch;
            case "macos": return "macOS " + arch;
            default: return target;
        }
    }

    private JToggleButton option(String target) {
        String text = title(target) + (target.equals(host) ? "  ·  本机" : "");
        JToggleButton item = new JToggleButton(text) {
            @Override protected void paintComponent(Graphics graphics) {
                boolean selected = isSelected();
                boolean hover = getModel().isRollover() && isEnabled();
                Color highlight = isEnabled() ? ACCENT : MUTED;
                Color fill = selected ? new Color(0xe4f5ef) : hover ? new Color(0xf1f8f7) : PAPER;
                paintSurface(this, graphics, fill, isFocusOwner() || selected || hover ? highlight : LINE, 12);
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.translate(12, (getHeight() - 16) / 2);
                if (selected) {
                    g.setColor(highlight);
                    g.fillRoundRect(0, 0, 16, 16, 6, 6);
                    g.setColor(PAPER);
                    g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.drawPolyline(new int[]{4, 7, 12}, new int[]{8, 11, 5}, 3);
                } else {
                    g.setColor(new Color(0xabbdc1));
                    g.drawRoundRect(0, 0, 15, 15, 6, 6);
                }
                g.dispose();
                super.paintComponent(graphics);
            }
        };
        configureButton(item);
        item.setName("target-" + target);
        item.setToolTipText(target);
        item.setForeground(INK);
        item.setHorizontalAlignment(SwingConstants.LEFT);
        item.setBorder(new EmptyBorder(8, 37, 8, 5));
        item.setMinimumSize(new Dimension(150, 34));
        item.addActionListener(event -> {
            original = null;
            updateCount();
        });
        return item;
    }

    void select(String value) {
        Set<String> chosen = new LinkedHashSet<>();
        for (String token : value.split(",", -1)) {
            String target = token.trim();
            if ("host".equals(target)) target = host;
            if (!buttons.containsKey(target)) throw new IllegalArgumentException("不支持的目标平台 " + token);
            chosen.add(target);
        }
        buttons.forEach((target, item) -> item.setSelected(chosen.contains(target)));
        original = value;
        updateCount();
    }

    private void updateCount() {
        long number = buttons.values().stream().filter(JToggleButton::isSelected).count();
        count.setForeground(number == 0 ? StudioStyle.ERROR : MUTED);
        count.setText(number == 0 ? "请至少选择一个平台" : "已选 " + number + " / " + buttons.size());
    }

    String value() {
        if (original != null) return original;
        StringJoiner result = new StringJoiner(",");
        buttons.forEach((target, item) -> {
            if (item.isSelected()) result.add(target);
        });
        return result.toString();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        buttons.values().forEach(button -> button.setEnabled(enabled));
        local.setEnabled(enabled && host != null);
        all.setEnabled(enabled);
    }
}
