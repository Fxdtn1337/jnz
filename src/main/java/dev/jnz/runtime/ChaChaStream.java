package dev.jnz.runtime;

import java.util.Arrays;

/** Java 8 运行时使用的 IETF ChaCha20。96 位 nonce，数据块计数器从 1 开始。 */
final class ChaChaStream {
    private ChaChaStream() {}

    // 输入布局为 nonce[12]、key[32]、密文。构建端由独立的 BC 实现生成密文。
    static void transform(byte[] data) {
        int[] state = new int[16];
        int[] block = new int[16];
        try {
            state[0] = 0x61707865;
            state[1] = 0x3320646e;
            state[2] = 0x79622d32;
            state[3] = 0x6b206574;
            for (int i = 0; i < 8; i++) state[4 + i] = word(data, 12 + 4 * i);
            state[12] = 1;
            for (int i = 0; i < 3; i++) state[13 + i] = word(data, 4 * i);
            for (int pos = 44; pos < data.length; pos += 64) {
                System.arraycopy(state, 0, block, 0, 16);
                for (int i = 0; i < 10; i++) {
                    quarter(block, 0, 4, 8, 12);
                    quarter(block, 1, 5, 9, 13);
                    quarter(block, 2, 6, 10, 14);
                    quarter(block, 3, 7, 11, 15);
                    quarter(block, 0, 5, 10, 15);
                    quarter(block, 1, 6, 11, 12);
                    quarter(block, 2, 7, 8, 13);
                    quarter(block, 3, 4, 9, 14);
                }
                for (int i = 0; i < 16; i++) block[i] += state[i];
                for (int i = 0; i < 64 && pos + i < data.length; i++)
                    data[pos + i] ^= (byte) (block[i >>> 2] >>> (8 * (i & 3)));
                state[12]++;
            }
        } finally {
            Arrays.fill(state, 0);
            Arrays.fill(block, 0);
        }
    }

    private static int word(byte[] bytes, int pos) {
        return (bytes[pos] & 255) | (bytes[pos + 1] & 255) << 8
                | (bytes[pos + 2] & 255) << 16 | bytes[pos + 3] << 24;
    }

    private static void quarter(int[] x, int a, int b, int c, int d) {
        x[a] += x[b];
        x[d] = Integer.rotateLeft(x[d] ^ x[a], 16);
        x[c] += x[d];
        x[b] = Integer.rotateLeft(x[b] ^ x[c], 12);
        x[a] += x[b];
        x[d] = Integer.rotateLeft(x[d] ^ x[a], 8);
        x[c] += x[d];
        x[b] = Integer.rotateLeft(x[b] ^ x[c], 7);
    }
}
