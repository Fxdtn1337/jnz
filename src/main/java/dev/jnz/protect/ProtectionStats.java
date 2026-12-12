package dev.jnz.protect;

/** 按实际保留的变换计数。混合字符串同时计入三种算法。 */
public class ProtectionStats {
    public int literals, aesLiterals, xorLiterals, chachaLiterals, mixedLiterals, dynamicSites;
    public int jumps, dispatchers, numbers, arithmetic, bitwise, increments, comparisons, switches, localSlots;
    public int floats, localNames, debugEntries, shuffledMethods, sharedReturns;
    public int skippedClasses, oversizedMethods, splitLiterals;

    public void literal(String cipher) {
        literals++;
        boolean mixed = "mixed".equals(cipher);
        if (mixed) mixedLiterals++;
        if (mixed || "aes".equals(cipher)) aesLiterals++;
        if (mixed || "xor".equals(cipher)) xorLiterals++;
        if (mixed || "chacha20".equals(cipher)) chachaLiterals++;
    }

    public boolean changed() {
        return literals + jumps + numbers + arithmetic + bitwise + increments + comparisons + switches + localSlots
                + floats + localNames + debugEntries + shuffledMethods + sharedReturns != 0;
    }

    public void merge(ProtectionStats stage) {
        literals += stage.literals;
        aesLiterals += stage.aesLiterals;
        xorLiterals += stage.xorLiterals;
        chachaLiterals += stage.chachaLiterals;
        mixedLiterals += stage.mixedLiterals;
        dynamicSites += stage.dynamicSites;
        jumps += stage.jumps;
        dispatchers += stage.dispatchers;
        numbers += stage.numbers;
        floats += stage.floats;
        localNames += stage.localNames;
        debugEntries += stage.debugEntries;
        shuffledMethods += stage.shuffledMethods;
        sharedReturns += stage.sharedReturns;
        arithmetic += stage.arithmetic;
        bitwise += stage.bitwise;
        increments += stage.increments;
        comparisons += stage.comparisons;
        switches += stage.switches;
        localSlots += stage.localSlots;
        skippedClasses += stage.skippedClasses;
        oversizedMethods += stage.oversizedMethods;
        splitLiterals += stage.splitLiterals;
    }
}
