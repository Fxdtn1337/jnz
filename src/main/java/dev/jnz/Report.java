package dev.jnz;

import dev.jnz.frontend.Program;
import dev.jnz.protect.ProtectionStats;
import dev.jnz.frontend.Frontend;
import dev.jnz.frontend.PreObfuscator;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.Collections;

final class Report {
    private Report() {}

    static byte[] compilation(byte[] report, List<List<Program>> groups, int methodLimit, int budget, boolean byPackage) {
        String original = new String(report, StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(original.substring(0, original.lastIndexOf('}')))
                .append(",\n  \"compilation\":{\"scope\":").append(quote(byPackage ? "package" : "global"))
                .append(",\"methodLimit\":").append(methodLimit).append(",\"irBudget\":").append(budget).append(",\"modules\":[");
        for (int i = 0; i < groups.size(); i++) {
            if (i > 0) out.append(',');
            List<Program> methods = groups.get(i);
            long bytes = 0; Set<Integer> owners = new java.util.HashSet<>();
            for (Program method : methods) { bytes += method.code.length / 3L * 9; owners.add(method.classId); }
            out.append("{\"id\":").append(i).append(",\"methods\":").append(methods.size())
                    .append(",\"classes\":").append(owners.size()).append(",\"estimatedIrBytes\":").append(bytes).append('}');
        }
        return out.append("]}\n}\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    static String transforms(java.util.Map<String,Integer> counts) {
        return counts.entrySet().stream().map(e -> quote(e.getKey()) + ":" + e.getValue())
                .collect(java.util.stream.Collectors.joining(", ", "{", "}"));
    }
    static byte[] render(String status, List<Program> programs, List<String[]> skips) {
        return render(status, programs, skips, Collections.<String[]>emptyList(), Collections.<Integer>emptySet(), Collections.<Frontend.Initializer>emptyList(),
                new PreObfuscator.Stats(), 0, 0, "", 0, 0, null);
    }
    static byte[] render(String status, List<Program> programs, List<String[]> skips, List<String[]> jvmOnly, Set<Integer> direct,
                         List<Frontend.Initializer> initializers, PreObfuscator.Stats pre, int bridges,
                         int loaderClasses, String nativeBackend, int compactedPools, int preservedPools, LaunchEntry launch) {
        return render(status, programs, skips, jvmOnly, direct, initializers, pre, bridges, loaderClasses, nativeBackend,
                compactedPools, preservedPools, launch, Collections.emptyList(), Collections.emptySet(), "module", new ProtectionStats());
    }

    static byte[] render(String status, List<Program> programs, List<String[]> skips, List<String[]> jvmOnly, Set<Integer> direct,
                         List<Frontend.Initializer> initializers, PreObfuscator.Stats pre, int bridges,
                         int loaderClasses, String nativeBackend, int compactedPools, int preservedPools, LaunchEntry launch,
                         List<String> externalFiles, Set<String> storedLibraries, String integrity, ProtectionStats loader) {
        String outputMode = storedLibraries.isEmpty() ? "embedded" : "direct";
        if (!externalFiles.isEmpty()) outputMode = "external";
        StringBuilder json = new StringBuilder("{\n  \"status\": ").append(quote(status))
                .append(",\n  \"version\": ").append(quote(CliInfo.VERSION))
                .append(",\n  \"entrypoint\": ").append(entrypoint(launch, programs))
                .append(",\n  \"jniBridges\": ").append(bridges)
                .append(",\n  \"loaderClasses\": ").append(loaderClasses)
                .append(",\n  \"integrity\": ").append("built".equals(status) ? quote(integrity) : "null")
                .append(",\n  \"nativeBackend\": ").append(quote(nativeBackend))
                .append(",\n  \"nativeOutput\": ").append("built".equals(status) ? quote(outputMode) : "null")
                .append(",\n  \"directLibraries\": [")
                .append(storedLibraries.stream().map(Report::quote).collect(java.util.stream.Collectors.joining(", ")))
                .append(']')
                .append(",\n  \"externalLibraries\": [")
                .append(externalFiles.stream().map(Report::quote).collect(java.util.stream.Collectors.joining(", ")))
                .append(']')
                .append(",\n  \"javaBridges\": ").append(programs.stream().mapToInt(Program::javaBridges).sum())
                .append(",\n  \"constantPools\": {\"compacted\":").append(compactedPools)
                .append(",\"preserved\":").append(preservedPools).append('}')
                .append(",\n  \"transforms\": ").append(transforms(pre.transforms))
                .append(",\n  \"preObfuscation\": ").append(protection(pre))
                .append(",\n  \"loaderObfuscation\": ").append(protection(loader))
                .append(",\n  \"methods\": [");
        for (int i=0; i<programs.size(); i++) {
            Program p = programs.get(i);
            if (i > 0) json.append(',');
            json.append("\n    {\"id\":").append(p.id).append(",\"class\":").append(quote(p.owner))
                .append(",\"entry\":").append(quote(p.entry))
                .append(",\"method\":").append(quote(p.name)).append(",\"descriptor\":").append(quote(p.desc));
            if (!p.nativeOwner.equals(p.owner)) {
                json.append(",\"nativeOwner\":").append(quote(p.nativeOwner))
                    .append(",\"nativeName\":").append(quote(p.nativeName))
                    .append(",\"nativeDescriptor\":").append(quote(p.nativeDesc));
            }
            json.append(",\"backend\":").append(quote(direct.contains(p.id) ? "direct" : "vm"))
                .append(",\"vmLayers\":").append(nativeBackend.isEmpty() || direct.contains(p.id)
                        ? 0 : nativeBackend.equals("rust") ? 2 : 1)
                .append(",\"links\":").append(p.links.size())
                .append(",\"javaBridges\":").append(p.javaBridges())
                .append(",\"handlers\":").append(p.handlers.length / 4)
                .append(",\"instructions\":").append(p.code.length/3).append('}');
        }
        json.append("\n  ],\n  \"initializers\": [");
        for (int i = 0; i < initializers.size(); i++) {
            Frontend.Initializer item = initializers.get(i);
            if (i > 0) json.append(',');
            json.append("\n    {\"class\":").append(quote(item.owner)).append(",\"entry\":").append(quote(item.entry))
                .append(",\"method\":").append(quote(item.name)).append(",\"descriptor\":").append(quote(item.descriptor))
                .append(",\"helper\":").append(quote(item.helperName)).append(",\"helperDescriptor\":").append(quote(item.helperDescriptor))
                .append(",\"retainedInstructions\":").append(item.retainedInstructions)
                .append(",\"loweredInstructions\":").append(item.loweredInstructions).append('}');
        }
        appendDiagnostics(json, "jvmOnly", jvmOnly);
        appendDiagnostics(json, "skips", skips);
        return json.append("\n  ]\n}\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendDiagnostics(StringBuilder json, String key, List<String[]> records) {
        json.append("\n  ],\n  ").append(quote(key)).append(": [");
        for (int i=0; i<records.size(); i++) {
            String[] s = records.get(i);
            if (i > 0) json.append(',');
            json.append("\n    {\"class\":").append(quote(s[0])).append(",\"method\":").append(quote(s[1]))
                .append(",\"descriptor\":").append(quote(s[2])).append(",\"reason\":").append(quote(s[3])).append('}');
        }
    }

    private static String protection(ProtectionStats stats) {
        return "{\"literals\":" + stats.literals
                + ",\"aesLiterals\":" + stats.aesLiterals
                + ",\"chachaLiterals\":" + stats.chachaLiterals
                + ",\"xorLiterals\":" + stats.xorLiterals
                + ",\"mixedLiterals\":" + stats.mixedLiterals
                + ",\"dynamicSites\":" + stats.dynamicSites
                + ",\"jumps\":" + stats.jumps
                + ",\"dispatchers\":" + stats.dispatchers
                + ",\"floats\":" + stats.floats
                + ",\"localNames\":" + stats.localNames
                + ",\"debugEntries\":" + stats.debugEntries
                + ",\"shuffledMethods\":" + stats.shuffledMethods
                + ",\"sharedReturns\":" + stats.sharedReturns
                + ",\"numbers\":" + stats.numbers
                + ",\"arithmetic\":" + stats.arithmetic
                + ",\"bitwise\":" + stats.bitwise
                + ",\"increments\":" + stats.increments
                + ",\"comparisons\":" + stats.comparisons
                + ",\"switches\":" + stats.switches
                + ",\"localSlots\":" + stats.localSlots
                + ",\"skippedClasses\":" + stats.skippedClasses
                + ",\"oversizedMethods\":" + stats.oversizedMethods
                + ",\"splitLiterals\":" + stats.splitLiterals
                + "}";
    }

    private static String entrypoint(LaunchEntry launch, List<Program> programs) {
        if (launch == null) return "null";
        String descriptor = launch.descriptor;
        return "{\"class\":" + quote(launch.binaryName) + ",\"launcher\":"
                + (launch.launcher == null ? "null" : quote(launch.launcher))
                + ",\"owner\":" + quote(launch.owner)
                + ",\"descriptor\":" + (descriptor == null ? "null" : quote(descriptor))
                + ",\"required\":" + launch.required + ",\"converted\":" + launch.converted(programs)
                + ",\"javaBridges\":" + launch.javaBridges(programs)
                + ",\"reason\":" + (launch.problem == null ? "null" : quote(launch.problem)) + "}";
    }
    static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i=0; i<value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 32 || Character.isSurrogate(c)) out.append(String.format("\\u%04x", (int)c));
            else out.append(c);
        }
        return out.append('"').toString();
    }
}
