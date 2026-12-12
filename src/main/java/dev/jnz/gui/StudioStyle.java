package dev.jnz.gui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import javax.swing.AbstractButton;
import javax.swing.ButtonModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.border.EmptyBorder;

final class StudioStyle {
    static final Color INK = new Color(0x182b35);
    static final Color MUTED = new Color(0x63757d);
    static final Color CANVAS = new Color(0xedf2f3);
    static final Color PAPER = Color.WHITE;
    static final Color LINE = new Color(0xdbe4e6);
    static final Color ACCENT = new Color(0x087e70);
    static final Color RAIL = new Color(0x12252e);
    static final Color RAIL_TEXT = new Color(0xb6c9ce);
    static final Color CONSOLE = new Color(0x142932);
    static final Color CONSOLE_TEXT = new Color(0xcde7e3);
    static final Color OK = new Color(0x167247);
    static final Color ERROR = new Color(0xa82b3e);
    private static final String UI_FONT = uiFont();

    private StudioStyle() {}

    static Font type(int size, int weight) { return new Font(UI_FONT, weight, size); }

    private static String uiFont() {
        String[] installed = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(java.util.Locale.ENGLISH);
        for (String preferred : new String[]{"Microsoft YaHei UI", "PingFang SC", "Noto Sans CJK SC", "Microsoft YaHei"}) {
            for (String actual : installed) if (actual.equalsIgnoreCase(preferred)) return preferred;
        }
        return Font.DIALOG;
    }

    static JLabel label(String text, int size, int weight, Color color) {
        JLabel result = new JLabel(text);
        result.setFont(type(size, weight));
        result.setForeground(color);
        return result;
    }

    static JTextField field(String key, String accessibleName) {
        JTextField result = new JTextField(18) {
            @Override protected void paintComponent(Graphics graphics) {
                paintSurface(this, graphics, isEnabled() ? new Color(0xf7fafb) : new Color(0xeff2f3),
                        isFocusOwner() ? ACCENT : LINE, 12);
                super.paintComponent(graphics);
                Object hint = getClientProperty("hint");
                if (getText().isEmpty() && hint != null && !isFocusOwner()) {
                    graphics.setColor(new Color(0x829399));
                    graphics.setFont(getFont());
                    int baseline = (getHeight() - graphics.getFontMetrics().getHeight()) / 2
                            + graphics.getFontMetrics().getAscent();
                    graphics.drawString(hint.toString(), 11, baseline);
                }
            }
        };
        result.setOpaque(false);
        result.setName(key);
        result.getAccessibleContext().setAccessibleName(accessibleName);
        result.setFont(type(13, Font.PLAIN));
        result.setForeground(INK);
        result.setBackground(new Color(0xf6f9fa));
        result.setCaretColor(INK);
        result.setSelectionColor(new Color(0xa3e9d9));
        result.setSelectedTextColor(INK);
        result.setBorder(new EmptyBorder(9, 11, 9, 11));
        result.setMinimumSize(new Dimension(56, 36));
        return result;
    }

    static JPanel surface(Color fill, Color border) {
        JPanel panel = new JPanel() {
            @Override protected void paintComponent(Graphics graphics) {
                paintSurface(this, graphics, fill, border, 22);
            }
        };
        panel.setOpaque(false);
        return panel;
    }

    static JCheckBox check(String text, boolean on) {
        JCheckBox result = new JCheckBox(text, on);
        result.setIcon(new Icon() {
            public int getIconWidth() { return 34; }
            public int getIconHeight() { return 20; }
            public void paintIcon(Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(result.isSelected() ? ACCENT : new Color(0xa9b9bd));
                g.fillRoundRect(x, y, 34, 20, 20, 20);
                g.setColor(PAPER);
                g.fillOval(x + (result.isSelected() ? 17 : 3), y + 3, 14, 14);
                g.dispose();
            }
        });
        result.setIconTextGap(10);
        result.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        result.setOpaque(false);
        result.setForeground(INK);
        result.setFont(type(13, Font.PLAIN));
        return result;
    }

    static void combo(JComboBox<?> combo) {
        combo.setFont(type(13, Font.PLAIN));
        combo.setForeground(INK);
        combo.setBackground(new Color(0xf7fafb));
        combo.setPreferredSize(new Dimension(180, 36));
        combo.setMinimumSize(new Dimension(80, 36));
        combo.setUI(new javax.swing.plaf.basic.BasicComboBoxUI() {
            @Override protected JButton createArrowButton() {
                JButton arrow = new JButton() {
                    @Override protected void paintComponent(Graphics g) {
                        Graphics2D canvas = (Graphics2D) g.create();
                        canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        canvas.setStroke(new BasicStroke(1.6f));
                        canvas.setColor(MUTED);
                        canvas.translate(getWidth() / 2, getHeight() / 2);
                        canvas.drawPolyline(new int[]{-4, 0, 4}, new int[]{-2, 2, -2}, 3);
                        canvas.dispose();
                    }
                };
                arrow.setBorder(null);
                arrow.setOpaque(false);
                return arrow;
            }
            @Override public void paint(Graphics g, JComponent component) {
                paintSurface(component, g, component.getBackground(), component.isFocusOwner() ? ACCENT : LINE, 12);
                paintCurrentValue(g, rectangleForCurrentValue(), false);
            }
        });
        combo.setOpaque(false);
        combo.setBorder(new EmptyBorder(3, 9, 3, 2));
        combo.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                setOpaque(index >= 0);
                setFont(type(13, Font.PLAIN));
                setForeground(combo.isEnabled() ? INK : MUTED);
                setBackground(selected ? new Color(0xdaf2ee) : PAPER);
                setBorder(new EmptyBorder(5, 4, 5, 4));
                return this;
            }
        });
    }

    enum ButtonKind { PRIMARY, SECONDARY, CONSOLE }

    static JButton button(String text, ButtonKind kind) {
        JButton result = new JButton(text) {
            @Override protected void paintComponent(Graphics graphics) {
                ButtonModel state = getModel();
                Color bg;
                Color border;
                if (kind == ButtonKind.PRIMARY) {
                    bg = !state.isEnabled() ? new Color(0xa5b3ce)
                            : state.isPressed() ? new Color(0x055348)
                            : state.isRollover() ? new Color(0x07685c) : ACCENT;
                    border = bg;
                } else if (kind == ButtonKind.CONSOLE) {
                    bg = state.isRollover() || state.isPressed() ? new Color(0x28454f) : new Color(0x1d3640);
                    border = new Color(0x36535c);
                } else {
                    bg = state.isPressed() ? new Color(0xd8e9e7) : state.isRollover() ? new Color(0xe9f5f2) : PAPER;
                    border = LINE;
                }
                paintSurface(this, graphics, bg, isFocusOwner() ? new Color(0x33b6a1) : border, 10);
                super.paintComponent(graphics);
            }
        };
        configureButton(result);
        result.setBorder(new EmptyBorder(8, 14, 8, 14));
        result.setForeground(kind == ButtonKind.PRIMARY ? PAPER : kind == ButtonKind.CONSOLE ? CONSOLE_TEXT : INK);
        return result;
    }

    static JToggleButton navigation(String text, Glyph glyph) {
        JToggleButton item = new JToggleButton(text, glyph) {
            @Override protected void paintComponent(Graphics graphics) {
                ButtonModel state = getModel();
                Color bg = state.isSelected() ? new Color(0x23534f)
                        : state.isRollover() ? new Color(0x203b45) : RAIL;
                Color border = isFocusOwner() ? new Color(0x33b6a1) : bg;
                paintSurface(this, graphics, bg, border, 10);
                if (state.isSelected()) {
                    Graphics2D canvas = (Graphics2D) graphics.create();
                    canvas.setColor(new Color(0x66dec5));
                    canvas.fillRoundRect(3, 8, 3, Math.max(4, getHeight() - 16), 4, 4);
                    canvas.dispose();
                }
                super.paintComponent(graphics);
            }
        };
        configureButton(item);
        item.setForeground(RAIL_TEXT);
        item.addItemListener(event -> item.setForeground(item.isSelected() ? new Color(0x97f4dd) : RAIL_TEXT));
        item.setHorizontalAlignment(SwingConstants.LEFT);
        item.setIconTextGap(8);
        item.setBorder(new EmptyBorder(10, 10, 10, 10));
        item.setMaximumSize(new Dimension(Integer.MAX_VALUE, item.getPreferredSize().height));
        return item;
    }

    static void configureButton(AbstractButton result) {
        result.setOpaque(false);
        result.setContentAreaFilled(false);
        result.setBorderPainted(false);
        result.setFocusPainted(false);
        result.setRolloverEnabled(true);
        result.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        result.setFont(type(13, Font.BOLD));
    }

    static void paintSurface(JComponent component, Graphics graphics, Color bg, Color line, int radius) {
        Graphics2D canvas = (Graphics2D) graphics.create();
        canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        canvas.setColor(bg);
        canvas.fillRoundRect(0, 0, component.getWidth() - 1, component.getHeight() - 1, radius, radius);
        canvas.setColor(line);
        canvas.drawRoundRect(0, 0, component.getWidth() - 1, component.getHeight() - 1, radius, radius);
        canvas.dispose();
    }

    enum Glyph implements Icon {
        PROJECT, TRANSFORM, MASK, TARGET, HELP;

        @Override public int getIconWidth() { return 18; }
        @Override public int getIconHeight() { return 18; }

        @Override public void paintIcon(Component context, Graphics graphics, int x, int y) {
            Graphics2D canvas = (Graphics2D) graphics.create();
            canvas.translate(x, y);
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            canvas.setColor(context.getForeground());
            canvas.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (this) {
                case PROJECT:
                    canvas.drawRoundRect(2, 5, 14, 10, 3, 3);
                    canvas.drawLine(3, 5, 3, 3);
                    canvas.drawLine(3, 3, 8, 3);
                    canvas.drawLine(8, 3, 10, 5);
                    break;
                case TRANSFORM:
                    canvas.drawPolyline(new int[]{3, 7, 3}, new int[]{4, 8, 12}, 3);
                    canvas.drawLine(10, 12, 15, 12);
                    break;
                case MASK:
                    canvas.drawPolygon(new int[]{9, 16, 15, 12, 9, 6, 3, 2},
                            new int[]{1, 4, 11, 15, 17, 15, 11, 4}, 8);
                    canvas.drawPolyline(new int[]{6, 8, 12}, new int[]{9, 11, 7}, 3);
                    break;
                case TARGET:
                    canvas.drawRoundRect(4, 4, 10, 10, 2, 2);
                    canvas.drawRoundRect(7, 7, 4, 4, 1, 1);
                    for (int offset = 6; offset <= 12; offset += 3) {
                        canvas.drawLine(offset, 1, offset, 4);
                        canvas.drawLine(offset, 14, offset, 17);
                        canvas.drawLine(1, offset, 4, offset);
                        canvas.drawLine(14, offset, 17, offset);
                    }
                    break;
                case HELP:
                    canvas.drawOval(2, 2, 14, 14);
                    canvas.drawArc(6, 4, 6, 6, -45, 245);
                    canvas.drawLine(9, 9, 9, 11);
                    canvas.fillOval(8, 12, 2, 2);
                    break;
                default:
                    throw new AssertionError(this);
            }
            canvas.dispose();
        }
    }
}
