package dev.jnz;

import dev.jnz.frontend.Program;
import java.util.*;

/** 按整类打包，可跨包合并，方法数与 IR 体积共同控制单个编译模块。 */
final class ModuleGrouping {
    private ModuleGrouping() {}

    static List<List<Program>> group(List<Program> programs, int budget, int methodLimit, int requested, boolean byPackage) {
        Map<Integer, List<Program>> classes = new LinkedHashMap<>();
        for (Program p : programs) classes.computeIfAbsent(p.classId, key -> new ArrayList<>()).add(p);
        List<List<Program>> groups = new ArrayList<>();
        List<Program> current = null;
        String previous = null;
        long used = 0;
        for (List<Program> methods : classes.values()) {
            String owner = methods.get(0).owner;
            String pkg = owner.substring(0, Math.max(0, owner.lastIndexOf('/')));
            long size = 0;
            for (Program method : methods) size += 9L * (method.code.length / 3);
            if (current == null || byPackage && !pkg.equals(previous)
                    || !current.isEmpty() && (used + size > budget || methodLimit > 0 && current.size() + methods.size() > methodLimit)) {
                current = new ArrayList<>(); groups.add(current); used = 0;
            }
            current.addAll(methods); used += size; previous = pkg;
        }
        // JNI 表以类为单位注册，同一类不能为达到方法上限而拆到不同库。
        while (groups.size() < requested) {
            int selected = -1, largest = 1;
            for (int i = 0; i < groups.size(); i++) {
                int count = countClasses(groups.get(i));
                if (count > largest) { selected = i; largest = count; }
            }
            if (selected < 0) break;
            List<Program> methods = groups.get(selected);
            int middle = largest / 2, split = 1;
            for (; split < methods.size(); split++)
                if (methods.get(split).classId != methods.get(split - 1).classId && --middle == 0) break;
            groups.set(selected, new ArrayList<>(methods.subList(0, split)));
            groups.add(selected + 1, new ArrayList<>(methods.subList(split, methods.size())));
        }
        return groups;
    }

    private static int countClasses(List<Program> methods) {
        int count = 0, previous = -1;
        for (Program method : methods) if (method.classId != previous) { previous = method.classId; count++; }
        return count;
    }
}
