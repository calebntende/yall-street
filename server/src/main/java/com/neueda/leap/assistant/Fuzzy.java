package com.neueda.leap.assistant;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Small typo-tolerant text helpers for the rule-based assistant. */
final class Fuzzy {

    private Fuzzy() {}

    static List<String> tokens(String text) {
        return Arrays.stream(text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9&.%$ ]", " ").split("\\s+"))
                .filter(t -> !t.isEmpty()).toList();
    }

    /** Exact, prefix (stems of 4+ letters) or typo match (edit distance 1 for 5+ letter words, 2 for 9+). */
    static boolean matches(String token, String keyword) {
        if (token.equals(keyword)) return true;
        if (keyword.length() >= 4 && token.length() >= 4 && (token.startsWith(keyword) || keyword.startsWith(token) && token.length() >= keyword.length() - 1)) return true;
        int allowed = keyword.length() >= 9 ? 2 : keyword.length() >= 5 ? 1 : 0;
        return allowed > 0 && token.length() >= 5 && Math.abs(token.length() - keyword.length()) <= allowed && distance(token, keyword) <= allowed;
    }

    static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1, prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            prev = cur;
        }
        return prev[b.length()];
    }
}
