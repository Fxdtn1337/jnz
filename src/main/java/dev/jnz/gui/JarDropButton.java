package dev.jnz.gui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.TransferHandler;

import static dev.jnz.gui.StudioStyle.*;

/** 文件选择与拖放共用输入路径处理。 */
final class JarDropButton extends JButton {
    JarDropButton(JButton browse, Consumer<File> accept, Consumer<String> notice) {
        super("拖入 JAR / APK，或点击选择");
        setName("drop-jar");
        setPreferredSize(new Dimension(280, 78));
        setMinimumSize(new Dimension(200, 60));
        setOpaque(false);
        setBorderPainted(false);
        setContentAreaFilled(false);
        setRolloverEnabled(true);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        addActionListener(event -> browse.doClick());
        setTransferHandler(new TransferHandler() {
            @Override public boolean canImport(TransferSupport support) {
                return isEnabled() && support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }

            @Override public boolean importData(TransferSupport support) {
                if (!canImport(support)) return false;
                try {
                    List<?> files = (List<?>) support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (files.size() == 1 && files.get(0) instanceof File) {
                        File file = (File) files.get(0);
                        String name = file.getName().toLowerCase(Locale.ROOT);
                        if (file.isFile() && (name.endsWith(".jar") || name.endsWith(".apk"))) {
                            accept.accept(file);
                            return true;
                        }
                    }
                    notice.accept("请拖入一个 .jar 或 .apk 文件");
                } catch (Exception error) {
                    notice.accept("无法读取拖入的文件 · " + error.getMessage());
                }
                return false;
            }
        });
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        boolean active = isFocusOwner() || getModel().isRollover();
        g.setColor(new Color(active ? 0xdaf3eb : 0xeff9f6));
        g.fillRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 18, 18);
        g.setColor(active ? ACCENT : new Color(0x8ccbbb));
        g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{5, 5}, 0));
        g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 18, 18);
        g.setFont(type(15, Font.BOLD));
        int left = (getWidth() - g.getFontMetrics().stringWidth(getText()) - 40) / 2;
        int mid = getHeight() / 2;
        g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(isEnabled() ? ACCENT : MUTED);
        g.drawLine(left + 12, mid - 11, left + 12, mid + 4);
        g.drawPolyline(new int[]{left + 5, left + 12, left + 19}, new int[]{mid - 4, mid - 11, mid - 4}, 3);
        g.drawPolyline(new int[]{left, left, left + 24, left + 24},
                new int[]{mid + 3, mid + 10, mid + 10, mid + 3}, 4);
        g.drawString(getText(), left + 40, mid + 5);
        g.dispose();
    }
}
