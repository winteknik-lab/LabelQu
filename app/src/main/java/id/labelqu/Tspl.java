package id.labelqu;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Menyusun perintah TSPL dari piksel ARGB (1 piksel = 1 dot, 203 dpi = 8 dot/mm). */
public final class Tspl {
    private Tspl() {}

    public static byte[] job(int[] argb, int w, int h, int widthMm, int heightMm,
                             int paper, int density, int copies, int threshold) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rowBytes = (w + 7) / 8;
        text(out, "SIZE " + widthMm + " mm," + heightMm + " mm\r\n");
        // paper: 0 = gap, 1 = black mark, 2 = kontinu
        text(out, paper == 1 ? "BLINE 2 mm,0 mm\r\n"
                : paper == 2 ? "GAP 0 mm,0 mm\r\n" : "GAP 2 mm,0 mm\r\n");
        text(out, "DENSITY " + density + "\r\n");
        text(out, "DIRECTION 1\r\n");
        text(out, "CLS\r\n");
        text(out, "BITMAP 0,0," + rowBytes + "," + h + ",0,");
        for (int y = 0; y < h; y++) {
            for (int b = 0; b < rowBytes; b++) {
                int value = 0xFF; // TSPL: bit 1 = putih, bit 0 = hitam
                for (int bit = 0; bit < 8; bit++) {
                    int x = b * 8 + bit;
                    if (x < w && isDark(argb[y * w + x], threshold)) value &= ~(0x80 >> bit);
                }
                out.write(value);
            }
        }
        text(out, "\r\nPRINT 1," + copies + "\r\n");
        return out.toByteArray();
    }

    /** ZPL (Zebra): bit 1 = hitam. */
    public static byte[] zpl(int[] argb, int w, int h, int paper, int copies, int threshold) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rowBytes = (w + 7) / 8, total = rowBytes * h;
        text(out, "^XA^PW" + w + "^LL" + h + "^LH0,0^MN" + (paper == 1 ? "M" : paper == 2 ? "N" : "Y")
                + "^FO0,0^GFA," + total + "," + total + "," + rowBytes + ",");
        String hex = "0123456789ABCDEF";
        for (byte v : pack(argb, w, h, threshold)) {
            out.write(hex.charAt((v >> 4) & 15));
            out.write(hex.charAt(v & 15));
        }
        text(out, "^FS^PQ" + copies + "^XZ\r\n");
        return out.toByteArray();
    }

    /** EPL2 (Zebra ZP450 dan sejenisnya): bit 0 = hitam. */
    public static byte[] epl(int[] argb, int w, int h, int paper, int copies, int threshold) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rowBytes = (w + 7) / 8;
        text(out, "\nN\nq" + w + "\n");
        text(out, paper == 2 ? "Q" + h + ",0\n" : paper == 1 ? "Q" + h + ",B16\n" : "Q" + h + ",16\n");
        text(out, "GW0,0," + rowBytes + "," + h + ",");
        for (byte v : pack(argb, w, h, threshold)) out.write(~v);
        text(out, "\nP" + copies + "\n");
        return out.toByteArray();
    }

    private static byte[] pack(int[] argb, int w, int h, int threshold) {
        int rowBytes = (w + 7) / 8;
        byte[] bits = new byte[rowBytes * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                if (isDark(argb[y * w + x], threshold)) bits[y * rowBytes + x / 8] |= (byte) (0x80 >> (x % 8));
        return bits;
    }

    static boolean isDark(int c, int threshold) {
        int a = c >>> 24, r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return a > 127 && (r * 299 + g * 587 + b * 114) / 1000 < threshold;
    }

    private static void text(ByteArrayOutputStream out, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.US_ASCII);
        out.write(bytes, 0, bytes.length);
    }
}
