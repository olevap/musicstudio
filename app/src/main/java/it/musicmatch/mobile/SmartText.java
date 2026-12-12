package it.musicmatch.mobile;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class SmartText {
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern OTHER = Pattern.compile("[^\\p{L}\\p{N}]");

    public static String key(String s) {
        return OTHER.matcher(
                MARKS.matcher(
                        Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT)
                ).replaceAll("")
        ).replaceAll("");
    }

    public static double similarity(String a, String b) {
        a = key(a);
        b = key(b);
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 1;
        int[] p = new int[b.length() + 1], q = p.clone(), r = p.clone();
        for (int j = 0; j <= b.length(); j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            q[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                q[j] = Math.min(Math.min(q[j - 1] + 1, p[j] + 1), p[j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    q[j] = Math.min(q[j], r[j - 2] + 1);
                }
            }
            int[] t = r; r = p; p = q; q = t;
        }
        return 1.0 - (double) p[b.length()] / Math.max(a.length(), b.length());
    }
}
