package dev.jnz.gui;

import dev.jnz.frontend.transform.Transform;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import javax.swing.*;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** 校验 GUI 事件和独立产物的具体指令，避免只统计开关或文件差异。 */
public final class TransformProbe {
    private static Component find(Container parent, String name) {
        for (Component component : parent.getComponents()) {
            if (name.equals(component.getName())) return component;
            if (component instanceof Container) {
                Component match = find((Container)component, name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }

    private static void gui(Path config) {
        WorkbenchForm form = new WorkbenchForm(null, message -> {});
        JTextField path = (JTextField)find(form, "config");
        path.setText(config.toString());
        path.postActionEvent();
        for (Transform pass : Transform.values()) {
            JCheckBox box = (JCheckBox)find(form, "transform-" + pass.name());
            require(box.isSelected() == (pass == Transform.ControlflowJump), pass.name());
            if (!box.isSelected()) box.doClick(0);
        }
        try {
            for (boolean build : new boolean[]{true, false})
                require(Arrays.asList(form.prepare(build).args).contains("--transforms=all"), "GUI arguments");
        } catch (Exception error) { throw new AssertionError(error); }
        ((JCheckBox)find(form, "pre-obfuscation")).doClick(0);
        for (Transform pass : Transform.values())
            require(!find(form, "transform-" + pass.name()).isEnabled(), "disabled " + pass);
    }

    private static ClassNode read(String name) throws Exception {
        try (JarFile file = new JarFile(name)) {
            ClassNode node = new ClassNode();
            new ClassReader(file.getInputStream(file.getEntry("Probe.class"))).accept(node, 0);
            return node;
        }
    }

    private static int count(ClassNode node, String method, int opcode) {
        int n = 0;
        for (MethodNode m : node.methods) if (m.name.equals(method))
            for (AbstractInsnNode insn : m.instructions) if (insn.getOpcode() == opcode) n++;
        return n;
    }

    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> gui(Paths.get("form.properties").toAbsolutePath()));
        ClassNode source = read("source8.jar");
        for (Transform pass : Transform.values()) {
            ClassNode output = read("source8-" + pass + ".jar");
            switch (pass) {
                case FlowIRRoundTrip:
                    require(count(source, "cases", TABLESWITCH) == 1 && count(output, "cases", LOOKUPSWITCH) == 1, "switch edges");
                    break;
                case SSARoundTrip:
                    require(count(source, "loop", IINC) > 0 && count(output, "loop", IINC) == 0
                            && count(output, "loop", ISTORE) > count(source, "loop", ISTORE), "SSA definitions");
                    break;
                case ControlflowFlatteningSSA:
                    require(count(output, "loop", LOOKUPSWITCH) == 1 && count(output, "loop", IINC) == 0, "SSA dispatch");
                    break;
                case ControlflowFlattening:
                    require(count(output, "cases", LOOKUPSWITCH) > 0, "frame islands");
                    break;
                case ControlflowJump:
                    require(count(output, "loop", ATHROW) > 0 && count(output, "exceptions", GOTO)
                            > count(source, "exceptions", GOTO), "jump and handler relay");
                    break;
                case ArithmeticSubstitute:
                    require(count(output, "loop", INEG) > count(source, "loop", INEG), "arithmetic");
                    break;
                case NumberBasicEncrypt:
                    require(count(output, "wide", LXOR) > 0, "number encoding");
                    break;
                case StringArrayedEncrypt:
                    require(count(output, "label", AALOAD) > 0, "string pool");
                    break;
                case RuntimeMaterial:
                    require(count(output, "<init>", INVOKESTATIC) > 0 && count(output, "<clinit>", PUTSTATIC)
                            > count(source, "<clinit>", PUTSTATIC), "material updates");
                    break;
                case AntiLLM:
                    require(output.sourceDebug != null && output.invisibleAnnotations != null, "analysis markers");
                    break;
                default: throw new AssertionError(pass);
            }
        }
        System.out.println("PASS Swing events and 10 structural checks");
    }
}
