package id.labelqu;

import java.util.ArrayList;
import java.util.List;

/** Mengubah "1-5, 8" menjadi indeks halaman (mulai 0). */
public final class Pages {
    private Pages() {}

    public static int[] parse(String text, int total) {
        List<Integer> list = new ArrayList<>();
        if (text.trim().isEmpty()) {
            for (int p = 0; p < total; p++) list.add(p);
        } else for (String part : text.split(",")) {
            String[] ends = part.split("-", -1);
            if (ends.length > 2) throw new IllegalArgumentException(part);
            int from = Integer.parseInt(ends[0].trim());
            int to = ends.length == 2 ? Integer.parseInt(ends[1].trim()) : from;
            if (from < 1 || to < from || to > total) throw new IllegalArgumentException(part);
            for (int p = from; p <= to; p++) list.add(p - 1);
        }
        int[] result = new int[list.size()];
        for (int n = 0; n < result.length; n++) result[n] = list.get(n);
        return result;
    }
}
