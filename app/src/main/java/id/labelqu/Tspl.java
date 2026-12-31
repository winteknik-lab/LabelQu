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
            int[] c = columns(bits, rowBytes, y, rows);
            if (c == null) continue;
            text(out, "BITMAP " + c[0] * 8 + "," + y + "," + (c[1] - c[0] + 1) + "," + rows + ",0,");
            for (int r = y; r < y + rows; r++)
                for (int x = c[0]; x <= c[1]; x++) out.write(~bits[r * rowBytes + x]); // 0 = hitam
            text(out, "\r\n");
        }
        text(out, "PRINT 1," + copies + "\r\n");
        return out.toByteArray();
    }

    /** TSPL dengan gambar PCX terkompresi: jauh lebih kecil daripada BITMAP. */
    public static byte[] tsplFast(int[] argb, int w, int h, int widthMm, int heightMm,
                                  int paper, int density, int copies, int threshold) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] image = pcx(pack(argb, w, h, threshold), w, h);
        text(out, "SIZE " + widthMm + " mm," + heightMm + " mm\r\n");
        text(out, paper == 1 ? "BLINE 2 mm,0 mm\r\n"
                : paper == 2 ? "GAP 0 mm,0 mm\r\n" : "GAP 2 mm,0 mm\r\n");
        text(out, "DENSITY " + density + "\r\nDIRECTION 1\r\n");
        text(out, "DOWNLOAD \"LQ.PCX\"," + image.length + ",");
        out.write(image, 0, image.length);
        text(out, "\r\nCLS\r\nPUTPCX 0,0,\"LQ.PCX\"\r\nPRINT 1," + copies + "\r\n");
        return out.toByteArray();
    }

    /** PCX hitam putih (1 bit) dengan kompresi RLE; bit 1 = putih. */
    static byte[] pcx(byte[] bits, int w, int h) {
        int rowBytes = (w + 7) / 8, lineBytes = rowBytes + rowBytes % 2;
        byte[] head = new byte[128];
        head[0] = 10; // PCX
        head[1] = 5;  // versi
        head[2] = 1;  // RLE
        head[3] = 1;  // bit per piksel
        word(head, 8, w - 1);
        word(head, 10, h - 1);
        word(head, 12, 203);
        word(head, 14, 203);
        head[19] = head[20] = head[21] = (byte) 255; // warna 1 = putih
        head[65] = 1; // jumlah bidang
        word(head, 66, lineBytes);
        word(head, 68, 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(head, 0, head.length);
        byte[] line = new byte[lineBytes];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < lineBytes; x++) line[x] = x < rowBytes ? (byte) ~bits[y * rowBytes + x] : -1;
            for (int x = 0; x < lineBytes; ) {
                int run = 1;
                while (run < 63 && x + run < lineBytes && line[x + run] == line[x]) run++;
                if (run > 1 || (line[x] & 0xC0) == 0xC0) out.write(0xC0 | run);
                out.write(line[x]);
                x += run;
            }
        }
        return out.toByteArray();
    }

    private static void word(byte[] data, int at, int value) {
        data[at] = (byte) value;
        data[at + 1] = (byte) (value >> 8);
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
            String previous = null;
            for (int r = y; r < y + total / rowBytes; r++) {
                char[] row = new char[rowBytes * 2];
                for (int x = 0; x < rowBytes; x++) {
                    byte v = bits[r * rowBytes + x];
                    row[x * 2] = hex.charAt((v >> 4) & 15);
                    row[x * 2 + 1] = hex.charAt(v & 15);
                }
                String line = new String(row);
                text(out, line.equals(previous) ? ":" : compress(line));
                previous = line;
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
            int[] c = columns(bits, rowBytes, y, rows);
            if (c == null) continue;
            text(out, "GW" + c[0] * 8 + "," + y + "," + (c[1] - c[0] + 1) + "," + rows + ",");
            for (int r = y; r < y + rows; r++)
                for (int x = c[0]; x <= c[1]; x++) out.write(~bits[r * rowBytes + x]);
            text(out, "\n");
        }
        text(out, "P" + copies + "\n");
        return out.toByteArray();
    }

    /** Satu baris heksadesimal dalam format terkompresi ZPL. */
    static String compress(String line) {
        int end = line.length();
        String tail = "";
        char last = line.charAt(end - 1);
        if (last == '0' || last == 'F') {
            while (end > 0 && line.charAt(end - 1) == last) end--;
            tail = last == '0' ? "," : "!";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < end; ) {
            char c = line.charAt(i);
            int run = 1;
            while (i + run < end && line.charAt(i + run) == c) run++;
            i += run;
            if (run > 1) {
                for (; run >= 400; run -= 400) out.append('z');
                if (run >= 20) out.append((char) ('g' + run / 20 - 1));
                if (run % 20 > 0) out.append((char) ('G' + run % 20 - 1));
            }
            out.append(c);
        }
        return out.append(tail).toString();
    }

    /** Kolom byte pertama dan terakhir yang berisi titik hitam, atau null jika kosong. */
    private static int[] columns(byte[] bits, int rowBytes, int y, int rows) {
        int first = rowBytes, last = -1;
        for (int r = y; r < y + rows; r++)
            for (int x = 0; x < rowBytes; x++)
                if (bits[r * rowBytes + x] != 0) {
                    first = Math.min(first, x);
                    last = Math.max(last, x);
                }
        return last < 0 ? null : new int[]{first, last};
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
