package dev.jnz.gui;

import dev.jnz.frontend.PreObfuscator;
import dev.jnz.JarLayout;
import dev.jnz.protect.BytecodePass;
import dev.jnz.protect.ProtectionStats;
import dev.jnz.pack.Bundle;
import dev.jnz.protect.LiteralMask;
import dev.jnz.runtime.StringMask;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import javax.swing.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/** 在进入原生前端之前检查真实字节码，并验证 GUI 传参和字符串记录。 */
public final class ProtectionProbe {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static Component find(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container) {
                Component nested = find((Container) child, name);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static void form(String config) {
        try {
            WorkbenchForm form = new WorkbenchForm(null, message -> {});
            JTextField path = (JTextField) find(form, "config");
            path.setText(config);
            path.postActionEvent();
            JComboBox<?> cipher = (JComboBox<?>) find(form, "string-cipher");
            check(cipher.getSelectedIndex() == 1);
            form.showPage("masks");
            form.setSize(680, form.getPreferredSize().height);
            form.doLayout();
            for (Component page : form.getComponents()) if (page.isVisible()) ((Container) page).doLayout();
            java.awt.image.BufferedImage screen = new java.awt.image.BufferedImage(form.getWidth(), form.getHeight(),
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = screen.createGraphics();
            form.printAll(graphics);
            graphics.dispose();
            javax.imageio.ImageIO.write(screen, "png", Paths.get(config).resolveSibling("settings.png").toFile());
            for (BytecodePass pass : BytecodePass.values()) {
                JCheckBox app = (JCheckBox) find(form, "app-" + pass.key);
                JCheckBox loader = (JCheckBox) find(form, "loader-" + pass.key);
                check(app.isSelected() && loader.isSelected() && app.isVisible() && app.getWidth() > 40);
                if (pass != BytecodePass.NUMBERS) app.doClick(0);
                if (pass != BytecodePass.LOCALS) loader.doClick(0);
            }
            cipher.setSelectedIndex(2);
            for (boolean build : new boolean[]{true, false}) {
                List<String> options = Arrays.asList(form.prepare(build).args);
                check(options.contains("--bytecode-profile=numbers") && options.contains("--string-cipher=chacha20"));
                check(options.contains("--loader-bytecode-profile=locals") == build);
            }
            ((JCheckBox) find(form, "pre-obfuscation")).doClick();
            check(!find(form, "app-numbers").isEnabled() && !cipher.isEnabled());
            check(find(form, "loader-locals").isEnabled());
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private static int count(ProtectionStats stats, BytecodePass pass) throws Exception {
        String field;
        switch (pass) {
            case DEBUG: field = "debugEntries"; break;
            case NAMES: field = "localNames"; break;
            case LOCALS: field = "localSlots"; break;
            case METHODS: field = "shuffledMethods"; break;
            default: field = pass.key;
        }
        return ProtectionStats.class.getField(field).getInt(stats);
    }

    private static void isolated(Path root, String key, byte[] original) throws Exception {
        for (BytecodePass pass : BytecodePass.values()) {
            Map<String, byte[]> items = new HashMap<>();
            items.put(key, original);
            Bundle.Layout layout = Bundle.plan(JarLayout.PLAIN, pass.key, "off", "off");
            ProtectionStats app = PreObfuscator.apply(items, "*", "", layout, "off", "off",
                    (o, m) -> false, BytecodePass.parse(pass.key));
            check(!Arrays.equals(original, items.get(key)));
            Path output = root.resolve(pass.key).resolve(key);
            Files.createDirectories(output.getParent());
            Files.write(output, items.get(key));
            Bundle.addGroup(items, layout, 0, Collections.singletonMap(0, "dev/jnz/gui/MaskFixture"));
            Bundle.addRuntime(items, layout);
            for (BytecodePass other : BytecodePass.values()) {
                check((count(app, other) > 0) == (pass == other));
                if (other != pass) check(count(layout.loaderStats, other) == 0);
            }
            ClassLoader loader = new ClassLoader(ProtectionProbe.class.getClassLoader()) {
                @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                    byte[] bytes = items.get(name.replace('.', '/') + ".class");
                    if (bytes == null) throw new ClassNotFoundException(name);
                    return defineClass(name, bytes, 0, bytes.length);
                }
            };
            int verified = 0;
            for (String path : items.keySet()) {
                if (!path.startsWith("dev/jnz/runtime/") || !path.endsWith(".class")) continue;
                String type = path.substring(0, path.length() - 6).replace('/', '.');
                Class.forName(type, false, loader).getDeclaredMethods();
                verified++;
            }
            check(verified == layout.runtimeClassCount());
            System.out.println(pass.key + " app=" + count(app, pass) + " loader=" + count(layout.loaderStats, pass)
                    + " verified=" + verified);
        }
    }

    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> form(args[0]));
        SecureRandom random = new SecureRandom();
        for (int n : new int[]{0, 1, 31, 32, 33, 64, 127, 4096}) {
            char[] chars = new char[n];
            for (int i = 0; i < n; i++) chars[i] = (char) random.nextInt();
            String text = new String(chars);
            for (String mode : Arrays.asList("aes", "xor", "mixed", "chacha20")) {
                int seed = random.nextInt() | 1;
                String encoded = LiteralMask.encode(text, seed, random, mode);
                check(text.equals(StringMask.reveal(encoded, seed)));
                if ("mixed".equals(mode)) {
                    check(!encoded.equals(LiteralMask.encode(text, seed, random, mode)));
                    byte[] raw = Base64.getDecoder().decode(encoded.substring(2));
                    raw[raw.length - 1] ^= 1;
                    try {
                        StringMask.reveal("M:" + Base64.getEncoder().encodeToString(raw), seed);
                        throw new AssertionError("accepted changed tag");
                    } catch (IllegalArgumentException expected) {
                        check(expected.getCause() instanceof javax.crypto.AEADBadTagException);
                    }
                }
            }
        }
        String key = "dev/jnz/gui/MaskFixture.class";
        byte[] original = Files.readAllBytes(Paths.get(args[1], key));
        Map<String, byte[]> files = new HashMap<>();
        files.put(key, original);
        isolated(Paths.get(args[2]).resolveSibling("isolated"), key, original);
        PreObfuscator.apply(files, "*", "", Bundle.plan(), "off", "off", (o, m) -> false, BytecodePass.parse("off"));
        check(files.get(key) == original);
        PreObfuscator.Stats stats = PreObfuscator.apply(files, "*", "", Bundle.plan(), "strong", "off");
        check(stats.sharedReturns > 0);
        check(stats.numbers > 0 && stats.bitwise > 0 && stats.arithmetic > 0 && stats.comparisons > 0
                && stats.increments > 0 && stats.localSlots >= 2 && stats.switches == 2 && stats.dispatchers >= 2);
        ClassNode type = new ClassNode();
        new ClassReader(files.get(key)).accept(type, 0);
        int switches = 0;
        for (MethodNode method : type.methods) for (AbstractInsnNode insn : method.instructions) {
            check(insn.getOpcode() != Opcodes.IINC && insn.getOpcode() != Opcodes.TABLESWITCH);
            if (insn instanceof LookupSwitchInsnNode) switches++;
        }
        check(switches == stats.switches + stats.dispatchers);
        Path dest = Paths.get(args[2], key);
        Files.createDirectories(dest.getParent());
        Files.write(dest, files.get(key));
        System.out.println("GUI + 32 codec cases + 8 tag mutations + ASM OK");
    }
}

class MaskFixture {
    static long fold(int a, int b) {
        double d = a > 0 ? -0.0d : 987.625d;
        float f = b < 0 ? -83.125f : 1.0f;
        long wide = ((long) a << 32) ^ b ^ Double.doubleToRawLongBits(d) ^ Float.floatToRawIntBits(f);
        int x = (a + b) ^ (a - b);
        for (int j = 0; j < 3; j++) x = (x | (b & a)) + (x ^ j);
        if (a > b) x += 65537;
        if (a <= b) x -= 784;
        if (a == b) x ^= -7;
        if (a != 0) x &= 0x3456789a;
        if (b < 0) x |= 0x76543210;
        switch (a) {
            case Integer.MIN_VALUE: x -= 3; break;
            case Integer.MAX_VALUE: x += 9; break;
            case -2: x *= -7; break;
            default: x ^= b;
        }
        switch (b) {
            case 0: x *= 3; break;
            case 1: x *= -5; break;
            case 2: x ^= 0xfedcba98; break;
            case 3: x += 2; break;
            default: x -= a;
        }
        return (x * 0x123456789abcdefL) ^ Long.MIN_VALUE ^ wide;
    }

    static String text(int x) {
        if (x == -1) return "MASK_TEST_LONG_RECORD";
        return x == 7 ? "MASK_TEST_中文/\u0000/\uD800/\uDC00/𐐀" : "MASK_TEST_another_literal";
    }

    public static void main(String[] args) {
        int[] values = {Integer.MIN_VALUE, Integer.MAX_VALUE, -2, -1, 0, 1, 2, 3, 7, 0x55555555};
        long acc = 9;
        for (int a : values) for (int b : values) acc = 31 * acc + fold(a, b);
        Random r = new Random(42);
        for (int i = 0; i < 1000; i++) acc = 31 * acc + fold(r.nextInt(), r.nextInt());
        System.out.println(acc + "|" + text(-1).hashCode() + "|" + (text(-1) == text(-1).intern()) + "|" + text(7).hashCode() + "|" + text(1).hashCode() + "|" + (text(7) == text(7).intern()));
    }
}
