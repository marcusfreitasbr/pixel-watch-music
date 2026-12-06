package dev.watchmusic;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * A minimal QR code encoder for short text such as the Add Music link: byte mode, error correction level M,
 * versions 1–9 (up to 180 bytes). Plain Java with no Android classes, so it can be tested on a PC.
 * Follows ISO/IEC 18004 the way Project Nayuki's reference encoder lays it out.
 */
final class QrCode {
    private static final int MAX_VERSION = 9; // keeps the byte-mode length field at 8 bits
    // Level M, indexed by version (0 unused).
    private static final int[] ECC_PER_BLOCK = { -1, 10, 16, 26, 18, 24, 16, 18, 22, 22 };
    private static final int[] ECC_BLOCKS = { -1, 1, 1, 1, 2, 2, 4, 4, 4, 5 };
    private static final int FORMAT_BITS_M = 0;

    /** The modules, [y][x], true = dark. No quiet zone; leave 4 light modules around it when drawing. */
    final boolean[][] modules;
    final int size;
    private final boolean[][] function;
    private final int version;

    private QrCode(int version) {
        this.version = version;
        size = version * 4 + 17;
        modules = new boolean[size][size];
        function = new boolean[size][size];
    }

    /** Encodes {@code text} as UTF-8. Throws IllegalArgumentException if it's too long. */
    static QrCode encode(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int version = 1;
        while (version <= MAX_VERSION && 4 + 8 + data.length * 8 > dataCodewords(version) * 8) version++;
        if (version > MAX_VERSION) throw new IllegalArgumentException("too long for a QR code: " + data.length);

        // Mode (byte), length, data, terminator, then pad to the capacity.
        int capacity = dataCodewords(version) * 8;
        Bits bits = new Bits();
        bits.add(0b0100, 4);
        bits.add(data.length, 8);
        for (byte b : data) bits.add(b & 0xff, 8);
        bits.add(0, Math.min(4, capacity - bits.length));
        bits.add(0, (8 - bits.length % 8) % 8);
        for (int pad = 0xEC; bits.length < capacity; pad ^= 0xEC ^ 0x11) bits.add(pad, 8);

        QrCode qr = new QrCode(version);
        qr.drawFunctionPatterns();
        qr.drawCodewords(qr.addEccAndInterleave(bits.toBytes()));
        // Pick the mask that scores best; any would be valid, the best is easiest to scan.
        int best = 0, bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            qr.applyMask(mask);
            qr.drawFormatBits(mask);
            int p = qr.penalty();
            if (p < bestPenalty) { best = mask; bestPenalty = p; }
            qr.applyMask(mask); // XOR again undoes it
        }
        qr.applyMask(best);
        qr.drawFormatBits(best);
        return qr;
    }

    // --- Capacity ---

    private static int rawDataModules(int ver) {
        int result = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int align = ver / 7 + 2;
            result -= (25 * align - 10) * align - 55;
            if (ver >= 7) result -= 36;
        }
        return result;
    }

    private static int dataCodewords(int ver) {
        return rawDataModules(ver) / 8 - ECC_PER_BLOCK[ver] * ECC_BLOCKS[ver];
    }

    // --- Function patterns ---

    private void set(int x, int y, boolean dark) {
        modules[y][x] = dark;
        function[y][x] = true;
    }

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) { // timing
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        drawFinder(3, 3);
        drawFinder(size - 4, 3);
        drawFinder(3, size - 4);
        int[] align = alignmentPositions();
        int n = align.length;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                if (i == 0 && j == 0 || i == 0 && j == n - 1 || i == n - 1 && j == 0) continue; // finder corners
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        set(align[i] + dx, align[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
                    }
                }
            }
        }
        drawFormatBits(0); // reserves the area; drawn for real once the mask is chosen
        if (version >= 7) {
            int rem = version;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            int bits = version << 12 | rem;
            for (int i = 0; i < 18; i++) {
                boolean bit = (bits >>> i & 1) != 0;
                int a = size - 11 + i % 3, b = i / 3;
                set(a, b, bit);
                set(b, a, bit);
            }
        }
    }

    private void drawFinder(int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx, y = cy + dy;
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                if (x >= 0 && x < size && y >= 0 && y < size) set(x, y, dist != 2 && dist != 4);
            }
        }
    }

    private int[] alignmentPositions() {
        if (version == 1) return new int[0];
        int n = version / 7 + 2;
        int step = (version * 8 + n * 3 + 5) / (n * 4 - 4) * 2;
        int[] result = new int[n];
        result[0] = 6;
        for (int i = n - 1, pos = size - 7; i >= 1; i--, pos -= step) result[i] = pos;
        return result;
    }

    private void drawFormatBits(int mask) {
        int data = FORMAT_BITS_M << 3 | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(8, i, bit(bits, i));
        set(8, 7, bit(bits, 6));
        set(8, 8, bit(bits, 7));
        set(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) set(14 - i, 8, bit(bits, i));
        for (int i = 0; i < 8; i++) set(size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) set(8, size - 15 + i, bit(bits, i));
        set(8, size - 8, true); // the dark module
    }

    private static boolean bit(int x, int i) {
        return (x >>> i & 1) != 0;
    }

    // --- Data ---

    private byte[] addEccAndInterleave(byte[] data) {
        int blocks = ECC_BLOCKS[version], ecc = ECC_PER_BLOCK[version];
        int raw = rawDataModules(version) / 8;
        int shortBlocks = blocks - raw % blocks;
        int shortLen = raw / blocks;
        byte[] divisor = rsDivisor(ecc);
        byte[][] out = new byte[blocks][];
        for (int i = 0, k = 0; i < blocks; i++) {
            int len = shortLen - ecc + (i < shortBlocks ? 0 : 1);
            byte[] dat = new byte[len];
            System.arraycopy(data, k, dat, 0, len);
            k += len;
            byte[] block = new byte[shortLen + 1];
            System.arraycopy(dat, 0, block, 0, len);
            System.arraycopy(rsRemainder(dat, divisor), 0, block, block.length - ecc, ecc);
            out[i] = block;
        }
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        for (int i = 0; i < out[0].length; i++) {
            for (int j = 0; j < blocks; j++) {
                // Short blocks have no byte at the padding position.
                if (i != shortLen - ecc || j >= shortBlocks) result.write(out[j][i]);
            }
        }
        return result.toByteArray();
    }

    private static byte[] rsDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = (byte) gfMultiply(result[j] & 0xff, root);
                if (j + 1 < degree) result[j] ^= result[j + 1];
            }
            root = gfMultiply(root, 0x02);
        }
        return result;
    }

    private static byte[] rsRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 0xff;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) result[i] ^= gfMultiply(divisor[i] & 0xff, factor);
        }
        return result;
    }

    private static int gfMultiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private void drawCodewords(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5; // skip the vertical timing column
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!function[y][x] && i < data.length * 8) {
                        modules[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private void applyMask(int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = x * y % 2 + x * y % 3 == 0; break;
                    case 6: invert = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (invert && !function[y][x]) modules[y][x] = !modules[y][x];
            }
        }
    }

    /** The standard's penalty score: long runs, 2×2 blocks, finder look-alikes, and dark/light balance. */
    private int penalty() {
        int result = 0, dark = 0;
        for (int pass = 0; pass < 2; pass++) { // rows, then columns
            for (int a = 0; a < size; a++) {
                StringBuilder line = new StringBuilder("0000"); // the quiet zone counts as light
                int run = 0;
                boolean prev = false;
                for (int b = 0; b < size; b++) {
                    boolean m = pass == 0 ? modules[a][b] : modules[b][a];
                    line.append(m ? '1' : '0');
                    if (b > 0 && m == prev) run++;
                    else { if (run >= 5) result += run - 2; run = 1; }
                    prev = m;
                }
                if (run >= 5) result += run - 2;
                line.append("0000");
                for (int k = line.indexOf("1011101"); k >= 0; k = line.indexOf("1011101", k + 1)) {
                    boolean before = k >= 4 && line.substring(k - 4, k).equals("0000");
                    boolean after = k + 11 <= line.length() && line.substring(k + 7, k + 11).equals("0000");
                    if (before || after) result += 40;
                }
            }
        }
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (modules[y][x]) dark++;
                if (x + 1 < size && y + 1 < size) {
                    boolean c = modules[y][x];
                    if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) result += 3;
                }
            }
        }
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        return result + k * 10;
    }

    /** A growable bit string, most significant bit first. */
    private static final class Bits {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private int current, length;

        void add(int value, int count) {
            for (int i = count - 1; i >= 0; i--) {
                current = current << 1 | (value >>> i & 1);
                if (++length % 8 == 0) { bytes.write(current); current = 0; }
            }
        }

        byte[] toBytes() { // only called once the length is a whole number of bytes
            return bytes.toByteArray();
        }
    }
}
