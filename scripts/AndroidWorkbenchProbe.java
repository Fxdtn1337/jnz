package dev.jnz.gui;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import javax.swing.*;

/** 在 EDT 上验证 APK 输入、目标选择和 Android 选项的实际事件路径。 */
public final class AndroidWorkbenchProbe {
    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                WorkbenchForm form = new WorkbenchForm(null, message -> {});
                Method accept = WorkbenchForm.class.getDeclaredMethod("acceptInput", File.class);
                accept.setAccessible(true); accept.invoke(form, new File(args[0]));
                WorkbenchForm.Job job = form.prepare(true);
                Field argv = WorkbenchForm.Job.class.getDeclaredField("args"); argv.setAccessible(true);
                List<String> command = Arrays.asList((String[]) argv.get(job));
                for (String option : Arrays.asList("--native-backend=zig", "--targets=host", "--apk-mode=both",
                        "--apk-signature-check=signer", "--apk-resources=rename", "--module-scope=global"))
                    if (!command.contains(option)) throw new AssertionError("GUI missing " + option + " " + command);
                if (!job.output.toString().endsWith("-native.apk")) throw new AssertionError("APK output suffix");
                Field fields = WorkbenchForm.class.getDeclaredField("fields"); fields.setAccessible(true);
                Map<?, ?> editors = (Map<?, ?>) fields.get(form);
                ((JTextField) editors.get("module-methods")).setText("16384");
                ((JTextField) editors.get("module-size")).setText("64M");
                WorkbenchForm.Job bulk = form.prepare(true);
                List<String> bulkArgs = Arrays.asList(bulk.args);
                if (!bulkArgs.contains("--module-methods=16384") || !bulkArgs.contains("--module-size=64M"))
                    throw new AssertionError("GUI large-batch settings were not forwarded");
                Field targets = WorkbenchForm.class.getDeclaredField("targets"); targets.setAccessible(true);
                TargetPicker picker = (TargetPicker) targets.get(form);
                Field options = TargetPicker.class.getDeclaredField("buttons"); options.setAccessible(true);
                Map<?, ?> buttons = (Map<?, ?>) options.get(picker);
                if (buttons.size() != 12) throw new AssertionError("Expected 12 platform buttons");
                for (Map.Entry<?, ?> item : buttons.entrySet()) if (item.getKey().toString().contains("android")) {
                    if (!((JToggleButton) item.getValue()).getText().startsWith("Android")) throw new AssertionError("Android label");
                }
                form.setEditing(false); form.setEditing(true);
                System.out.println("ANDROID_GUI_OK APK input, Zig, automatic ABI, protection options, output suffix, 12 targets");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
