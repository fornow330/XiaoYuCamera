package cc.fornow.camera;

/**
 * 最小 QR 编码器：byte 模式（UTF-8），版本 1-6，纠错等级 M。
 * 只依赖 java 基础库，方便在单元测试里校验矩阵。
 */
public final class QrEncoder {

    private static final int[] ECC_PER_BLOCK_M = {-1, 10, 16, 26, 18, 24, 16};
    private static final int[] NUM_BLOCKS_M = {-1, 1, 1, 1, 2, 2, 4};
    private static final int[][] ALIGN = {
            {}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}
    };

    /** 返回 0/1 矩阵；内容太长返回 null */
    public static int[][] encode(String text) {
        try {
            byte[] data = text.getBytes("UTF-8");
            int ver = -1;
            for (int v = 1; v <= 6; v++) {
                int cap = dataCodewords(v) * 8 - 4 - (v <= 9 ? 8 : 16);
                if (data.length * 8 <= cap) { ver = v; break; }
            }
            if (ver < 0) return null;
            int size = 17 + 4 * ver;
            int[][] m = new int[size][size];
            boolean[][] fn = new boolean[size][size];   // 是否为功能图形

            drawFunctionPatterns(m, fn, ver);

            int[] bits = dataBits(data, ver);
            int[] all = addEcc(bits, ver);
            placeData(m, fn, all, ver);

            int bestMask = 0, bestPenalty = Integer.MAX_VALUE;
            int[][] best = null;
            for (int mask = 0; mask < 8; mask++) {
                int[][] copy = clone(m);
                applyMask(copy, fn, mask);
                drawFormat(copy, mask);
                int pen = penalty(copy);
                if (pen < bestPenalty) {
                    bestPenalty = pen;
                    bestMask = mask;
                    best = copy;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------- 容量 ---------- */

    static int rawModules(int ver) {
        int r = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int na = ALIGN[ver].length;
            r -= (25 * na - 10) * na - 55;
        }
        return r;
    }

    static int dataCodewords(int ver) {
        return rawModules(ver) / 8 - ECC_PER_BLOCK_M[ver] * NUM_BLOCKS_M[ver];
    }

    /* ---------- 数据位 ---------- */

    static int[] dataBits(byte[] data, int ver) {
        int cap = dataCodewords(ver) * 8;
        int[] out = new int[cap];
        int q = 0;
        q = put(out, q, 0b0100, 4);
        q = put(out, q, data.length, ver <= 9 ? 8 : 16);
        for (byte b : data) q = put(out, q, b & 0xFF, 8);
        q = put(out, q, 0, Math.min(4, cap - q));   // 终止符
        int pad = 0xEC;
        while (q < cap) {
            q = put(out, q, pad, Math.min(8, cap - q));
            pad = pad == 0xEC ? 0x11 : 0xEC;
        }
        return out;
    }

    static int put(int[] arr, int p, int val, int n) {
        for (int i = n - 1; i >= 0; i--) {
            if (p < arr.length) arr[p] = (val >> i) & 1;
            p++;
        }
        return p;
    }

    /* ---------- 纠错 ---------- */

    static int[] addEcc(int[] dataBits, int ver) {
        int dataCount = dataBits.length / 8;
        int eccLen = ECC_PER_BLOCK_M[ver];
        int blocks = NUM_BLOCKS_M[ver];
        byte[] data = new byte[dataCount];
        for (int i = 0; i < dataCount; i++) {
            int v = 0;
            for (int b = 0; b < 8; b++) v = (v << 1) | dataBits[i * 8 + b];
            data[i] = (byte) v;
        }
        int shortBlock = dataCount / blocks;
        int numLong = dataCount % blocks;
        int[] eccBlock = new int[eccLen * blocks];
        int[] datBlock = new int[dataCount];
        // 分块（前 numLong 块多 1 字节）
        int idx = 0;
        for (int blk = 0; blk < blocks; blk++) {
            int len = shortBlock + (blk >= blocks - numLong ? 1 : 0);
            byte[] chunk = new byte[len];
            System.arraycopy(data, idx, chunk, 0, len);
            idx += len;
            int[] e = rsEncode(chunk, eccLen);
            System.arraycopy(e, 0, eccBlock, blk * eccLen, eccLen);
        }
        // 交错数据码字
        int pos = 0;
        for (int i = 0; i <= shortBlock; i++) {
            for (int blk = 0; blk < blocks; blk++) {
                int len = shortBlock + (blk >= blocks - numLong ? 1 : 0);
                if (i < len) {
                    int off = 0;
                    for (int b2 = 0; b2 < blk; b2++) off += shortBlock + (b2 >= blocks - numLong ? 1 : 0);
                    datBlock[pos++] = data[off + i] & 0xFF;
                }
            }
        }
        int[] all = new int[pos + eccBlock.length];
        System.arraycopy(datBlock, 0, all, 0, pos);
        // 交错纠错码字
        int ep = pos;
        for (int i = 0; i < eccLen; i++) {
            for (int blk = 0; blk < blocks; blk++) {
                all[ep++] = eccBlock[blk * eccLen + i] & 0xFF;
            }
        }
        return all;
    }

    /** GF(256) Reed-Solomon 生成 eccLen 个纠错码字 */
    static int[] rsEncode(byte[] data, int eccLen) {
        int[] gen = rsGenerator(eccLen);
        int[] rem = new int[eccLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, eccLen - 1);
            rem[eccLen - 1] = 0;
            for (int i = 0; i < eccLen; i++) {
                rem[i] ^= gfMul(gen[i], factor);
            }
        }
        return rem;
    }

    static int[] rsGenerator(int degree) {
        int[] result = new int[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = gfMul(result[j], root);
                if (j + 1 < degree) result[j] ^= result[j + 1];
            }
            root = gfMul(root, 0x02);
        }
        return result;
    }

    static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z & 0xFF;
    }

    /* ---------- 功能图形 ---------- */

    static void drawFunctionPatterns(int[][] m, boolean[][] fn, int ver) {
        int size = m.length;
        // timing
        for (int i = 0; i < size; i++) {
            setFn(m, fn, 6, i, i % 2 == 0);
            setFn(m, fn, i, 6, i % 2 == 0);
        }
        // finder 三个
        finder(m, fn, 3, 3);
        finder(m, fn, size - 4, 3);
        finder(m, fn, 3, size - 4);
        // alignment
        int[] pos = ALIGN[ver];
        for (int i = 0; i < pos.length; i++) {
            for (int j = 0; j < pos.length; j++) {
                boolean corner = (i == 0 && j == 0) || (i == 0 && j == pos.length - 1)
                        || (i == pos.length - 1 && j == 0);
                if (corner) continue;
                align(m, fn, pos[i], pos[j]);
            }
        }
        // 预留格式区（掩码选定后重画）
        for (int i = 0; i <= 8; i++) {
            fn[8][i] = true;
            fn[i][8] = true;
        }
        for (int i = 0; i < 8; i++) {
            fn[8][size - 1 - i] = true;
            fn[size - 1 - i][8] = true;
        }
        fn[size - 8][8] = true; // dark module
    }

    static void finder(int[][] m, boolean[][] fn, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx, y = cy + dy;
                if (x < 0 || y < 0 || x >= m.length || y >= m.length) continue;
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFn(m, fn, x, y, dist != 2 && dist != 4);
            }
        }
    }

    static void align(int[][] m, boolean[][] fn, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int x = cx + dx, y = cy + dy;
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFn(m, fn, x, y, dist != 1);
            }
        }
    }

    static void setFn(int[][] m, boolean[][] fn, int x, int y, boolean dark) {
        m[y][x] = dark ? 1 : 0;
        fn[y][x] = true;
    }

    static int[][] clone(int[][] a) {
        int[][] b = new int[a.length][];
        for (int i = 0; i < a.length; i++) b[i] = a[i].clone();
        return b;
    }

    /* ---------- 数据落位 ---------- */

    static void placeData(int[][] m, boolean[][] fn, int[] codewords, int ver) {
        int size = m.length;
        int bitIdx = 0;
        boolean upward = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                int y = upward ? size - 1 - vert : vert;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (fn[y][x]) continue;
                    int bit = 0;
                    if (bitIdx < codewords.length * 8) {
                        bit = (codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1;
                        bitIdx++;
                    }
                    m[y][x] = bit;
                }
            }
            upward = !upward;
        }
    }

    static void applyMask(int[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (fn[y][x]) continue;
                boolean inv;
                switch (mask) {
                    case 0: inv = (x + y) % 2 == 0; break;
                    case 1: inv = y % 2 == 0; break;
                    case 2: inv = x % 3 == 0; break;
                    case 3: inv = (x + y) % 3 == 0; break;
                    case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                    case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (inv) m[y][x] ^= 1;
            }
        }
    }

    static void drawFormat(int[][] m, int mask) {
        int data = (0 << 3) | mask;          // 纠错等级 M 的 formatBits = 0
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int fmt = ((data << 10) | rem) ^ 0x5412;
        int size = m.length;
        // 第一份（左上）
        for (int i = 0; i <= 5; i++) m[i][8] = (fmt >>> i) & 1;
        m[7][8] = (fmt >>> 6) & 1;
        m[8][8] = (fmt >>> 7) & 1;
        m[8][7] = (fmt >>> 8) & 1;
        for (int i = 9; i < 15; i++) m[8][14 - i] = (fmt >>> i) & 1;
        // 第二份（右下）
        for (int i = 0; i < 8; i++) m[8][size - 1 - i] = (fmt >>> i) & 1;
        for (int i = 8; i < 15; i++) m[size - 15 + i][8] = (fmt >>> i) & 1;
        m[size - 8][8] = 1;
    }

    static int penalty(int[][] m) {
        int size = m.length;
        int pen = 0;
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 1; x < size; x++) {
                if (m[y][x] == m[y][x - 1]) run++;
                else { if (run >= 5) pen += run - 2; run = 1; }
            }
            if (run >= 5) pen += run - 2;
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (m[y][x] == m[y - 1][x]) run++;
                else { if (run >= 5) pen += run - 2; run = 1; }
            }
            if (run >= 5) pen += run - 2;
        }
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                int c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) pen += 3;
            }
        }
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size - 10; x++) {
                if (m[y][x] == 1 && m[y][x + 1] == 0 && m[y][x + 2] == 1 && m[y][x + 3] == 1
                        && m[y][x + 4] == 1 && m[y][x + 5] == 0 && m[y][x + 6] == 1) pen += 40;
                if (m[y][x] == 1 && m[y][x + 1] == 0 && m[y][x + 2] == 1
                        && m[y][x + 3] == 1 && m[y][x + 4] == 1 && m[y][x + 5] == 0
                        && m[y][x + 6] == 1) pen += 40;
            }
        }
        for (int x = 0; x < size; x++) {
            for (int y = 0; y < size - 10; y++) {
                if (m[y][x] == 1 && m[y + 1][x] == 0 && m[y + 2][x] == 1 && m[y + 3][x] == 1
                        && m[y + 4][x] == 1 && m[y + 5][x] == 0 && m[y + 6][x] == 1) pen += 40;
            }
        }
        int dark = 0;
        for (int[] row : m) for (int v : row) dark += v;
        int total = size * size;
        pen += Math.abs(dark * 20 - total * 10) / total * 10;
        return pen;
    }
}
