package id.labelqu;

/** Mengubah area abu-abu yang luas (mis. tulisan "COD") menjadi bayangan titik-titik, atau menghapusnya. */
public final class Shade {
    public static final int BOLD = 0, SHADOW = 1, REMOVE = 2;
    private static final int BLACK_BELOW = 70, WHITE_FROM = 235, REACH = 3;

    private static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};

    private Shade() {}

    /** level 1..12: kerapatan titik bayangan dari 16. */
    public static void apply(int[] px, int w, int h, int mode, int level) {
        if (mode == BOLD) return;
        int[] lum = new int[w * h];
        for (int n = 0; n < lum.length; n++) {
            int c = px[n];
            lum[n] = (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000;
        }
        // Abu-abu rata (3x3 bernada sama) menandai tulisan latar; tepi huruf hitam tidak rata.
        boolean[] near = new boolean[w * h];
        for (int y = 1; y < h - 1; y++)
            for (int x = 1; x < w - 1; x++) {
                int center = lum[y * w + x];
                if (center < BLACK_BELOW || center >= WHITE_FROM) continue; // lewati cepat
                int min = 255, max = 0;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int v = lum[(y + dy) * w + x + dx];
                        min = Math.min(min, v);
                        max = Math.max(max, v);
                    }
                if (min < BLACK_BELOW || max >= WHITE_FROM || max - min > 30) continue;
                for (int ny = Math.max(0, y - REACH); ny <= Math.min(h - 1, y + REACH); ny++)
                    for (int nx = Math.max(0, x - REACH); nx <= Math.min(w - 1, x + REACH); nx++)
                        near[ny * w + nx] = true;
            }
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int n = y * w + x;
                if (!near[n] || lum[n] < BLACK_BELOW) continue;
                boolean dot = mode == SHADOW && lum[n] < WHITE_FROM
                        && BAYER[(y & 3) * 4 + (x & 3)] < level;
                px[n] = dot ? 0xFF000000 : 0xFFFFFFFF;
            }
    }
}
