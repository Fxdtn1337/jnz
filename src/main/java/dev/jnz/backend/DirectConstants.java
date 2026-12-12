package dev.jnz.backend;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.objectweb.asm.Opcodes.*;

/** 直编方法共享的数值池。按原始位去重，保留负零、NaN 载荷和整数截断语义。 */
final class DirectConstants {
    private final Map<Long, Integer> slots = new LinkedHashMap<>();

    int slot(int op, int x, int y) {
        long bits;
        switch (op) {
            case BIPUSH: case FCONST_0: bits = Integer.toUnsignedLong(x); break;
            case LCONST_0: case DCONST_0: bits = (long) y << 32 | Integer.toUnsignedLong(x); break;
            case IINC: bits = Integer.toUnsignedLong(y); break;
            default: return -1;
        }
        return slots.computeIfAbsent(bits, ignored -> slots.size());
    }

    boolean isEmpty() { return slots.isEmpty(); }

    byte[] encode() {
        ByteBuffer data = ByteBuffer.allocate(Math.multiplyExact(slots.size(), 8)).order(ByteOrder.LITTLE_ENDIAN);
        for (long bits : slots.keySet()) data.putLong(bits);
        return data.array();
    }
}
