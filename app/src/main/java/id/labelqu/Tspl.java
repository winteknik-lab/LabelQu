package id.labelqu;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Menyusun perintah TSPL dari piksel ARGB (1 piksel = 1 dot, 203 dpi = 8 dot/mm). */
public final class Tspl {
    private Tspl() {}

    private static final int BAND = 64; // baris per potongan gambar

    public static byte[] job(int[] argb, int w, int h, int widthMm, int heightMm,
                             int paper, int density, int copies, int threshold) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rowBytes = (w + 7) / 8;
        byte[] bits = pack(argb, w, h, threshold);
        text(out, "SIZE " + widthMm + " mm," + heightMm + " mm\r\n");
        // paper: 0 = gap, 1 = black mark, 2 = kontinu
        text(out, paper == 1 ? "BLINE 2 mm,0 mm\r\n"
                : paper == 2 ? "GAP 0 mm,0 mm\r\n" : "GAP 2 mm,0 mm\r\n");
        text(out, "DENSITY " + density + "\r\nDIRECTION 1\r\nCLS\r\n");
        for (int y = 0; y < h; y += BAND) {
            int rows = Math.min(BAND, h - y);
            if (blank(bits, y * rowBytes, rows * rowBytes)) continue;
            text(out, "BITMAP 0," + y + "," + rowBytes + "," + rows + ",0,");
            for (int n = y * rowBytes; n < (y + rows) * rowBytes; n++) out.write(~bits[n]); // 0 = hitam
            text(out, "\r\n");
        }
        text(out, "PRINT 1," + copies + "\r\n");
        return out.toByteArray();
    }

    /** ZPL (Zebra): bit 1 = hitam. */
    public static byte[] zpl(int[] argb, int w, int h, int paper, int copies, int threshold) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rowBytes = (w + 7) / 8;
        byte[] bits = pack(argb, w, h, threshold);
        String hex = "0123456789ABCDEF";
        text(out, "^XA^PW" + w + "^LL" + h + "^LH0,0^MN" + (paper == 1 ? "M" : paper == 2 ? "N" : "Y"));
        for (int y = 0; y < h; y += BAND) {
            int total = Math.min(BAND, h - y) * rowBytes;
            if (blank(bits, y * rowBytes, total)) continue;
            text(out, "^FO0," + y + "^GFA," + total + "," + total + "," + rowBytes + ",");
            for (int n = y * rowBytes; n < y * rowBytes + total; n++) {
                out.write(hex.charAt((bits[n] >> 4) & 15));
                out.write(hex.charAt(bits[n] & 15));
            }
            text(out, "^FS\r\n");
        }
        text(out, "^PQ" + copies + "^XZ\r\n");
        return out.toByteArray();
    }

    /** EPL2 (Zebra ZP450 dan sejenisnya): bit 0 = hitam. */
    public static byte[] epl(int[] argb, int w, int h, int paper, int copies, int threshold) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rowBytes = (w + 7) / 8;
        byte[] bits = pack(argb, w, h, threshold);
        text(out, "\nN\nq" + w + "\n");
        text(out, paper == 2 ? "Q" + h + ",0\n" : paper == 1 ? "Q" + h + ",B16\n" : "Q" + h + ",16\n");
        for (int y = 0; y < h; y += BAND) {
            int rows = Math.min(BAND, h - y);
            if (blank(bits, y * rowBytes, rows * rowBytes)) continue;
            text(out, "GW0," + y + "," + rowBytes + "," + rows + ",");
            for (int n = y * rowBytes; n < (y + rows) * rowBytes; n++) out.write(~bits[n]);
            text(out, "\n");
        }
        text(out, "P" + copies + "\n");
        return out.toByteArray();
    }

    private static boolean blank(byte[] bits, int from, int length) {
        for (int n = from; n < from + length; n++) if (bits[n] != 0) return false;
        return true;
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
