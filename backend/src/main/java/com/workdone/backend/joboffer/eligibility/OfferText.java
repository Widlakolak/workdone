package com.workdone.backend.joboffer.eligibility;

import org.springframework.web.util.HtmlUtils;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class OfferText {
    private static final Pattern BREAK = Pattern.compile("(?i)<(?:br\\s*/?|/?(?:p|li|div|tr|h[1-6]))(?:\\s[^<>]{0,256})?>");
    private static final Pattern TAG = Pattern.compile("<[^<>]{1,256}>");

    private OfferText() {}

    static String bounded(String input, int limit) {
        if (input == null) return "";
        return input.substring(0, Math.min(input.length(), limit)).replaceAll("[\\p{Cc}&&[^\\n\\t]]", " ").strip();
    }

    static String text(String input) {
        var limited = bounded(input, 24_000);
        return HtmlUtils.htmlUnescape(TAG.matcher(BREAK.matcher(limited).replaceAll("\n")).replaceAll(" "))
                .replace('\u00a0', ' ').replace('\u202f', ' ');
    }

    static String fold(String input) {
        return Normalizer.normalize(input.toLowerCase(Locale.ROOT).replace('ł', 'l'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").strip();
    }

    static boolean contains(String where, String term) {
        return !term.isBlank() && Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(term)
                + "(?![\\p{L}\\p{N}_])").matcher(where).find();
    }
}
