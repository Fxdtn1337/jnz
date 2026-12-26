package dev.jnz;

import dev.jnz.frontend.Frontend;
import dev.jnz.frontend.Program;
import java.nio.file.*;
import java.util.*;

/** 对实际 12000 方法前端结果验证不同批量目标和跨包策略，不启动 native 编译。 */
public final class ModuleGroupingProbe {
    public static void main(String[] args) throws Exception {
        Archive archive = Archive.read(Paths.get(args[0]), false, InspectionProgress.NONE);
        List<Program> programs = Frontend.transform(archive.entries, "bulk/p*#m*", "", true).programs;
        if (programs.size() != 12000) throw new AssertionError("fixture method count");
        check(programs, 4096, 1, false, 3);
        check(programs, 8192, 1, false, 2);
        check(programs, 0, 1, false, 1);
        check(programs, 4096, 1, true, 60);
        check(programs, 4096, 8, false, 8);
        check(programs, 20, 1, false, 120);
        System.out.println("MODULE_GROUPING_OK 12000 methods, batches 4096/8192/unlimited, package compatibility, whole-class routing, requested bridge count");
    }
    private static void check(List<Program> programs, int limit, int requested, boolean byPackage, int expected) {
        List<List<Program>> groups = ModuleGrouping.group(programs, 16 << 20, limit, requested, byPackage);
        if (groups.size() != expected) throw new AssertionError("module count " + groups.size() + " != " + expected);
        Set<Integer> ids = new HashSet<>(); Map<Integer, Integer> routes = new HashMap<>();
        for (int i = 0; i < groups.size(); i++) {
            List<Program> group = groups.get(i);
            for (Program p : group) {
                if (!ids.add(p.id)) throw new AssertionError("duplicate method");
                Integer previous = routes.putIfAbsent(p.classId, i);
                if (previous != null && previous != i) throw new AssertionError("class split across modules");
            }
            if (limit >= 100 && group.size() > limit) throw new AssertionError("method limit");
        }
        if (ids.size() != programs.size()) throw new AssertionError("missing method");
    }
}
