package com.workdone.backend.ai.model;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.workdone.backend.common.model.JobOfferRecord;
import org.jsoup.Jsoup;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** Only public listing fields are eligible. Redaction is a heuristic, not anonymization. */
@JsonPropertyOrder({"title", "description", "truncated"})
record OfferAiInput(String title, String description, boolean truncated) {
    static final String VERSION = "listing-nfkc-v2";
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?iu)-----BEGIN [^-]{0,40}PRIVATE KEY|\\p{Cs}|[\\p{Cc}&&[^\\t\\n\\r]]|\\uFFFD");
    private static final Pattern HIDDEN = Pattern.compile("(?i)(?:display:\\s*none|visibility:\\s*hidden)");
    private static final Pattern SECRET = Pattern.compile(
            "(?iu)\\bbearer\\s+\\S+|"
            + "\\b(?:[\\w-]{0,64}?(?:api[_ -]?key|password|passwd|hasło|secret|token|authorization|access[_ -]?key|client[_ -]?secret))"
            + "[\"']?\\s*[:=]\\s*(?:\"[^\"]*\"|'[^']*'|(?:bearer\\s+|basic\\s+)?\\S+)|"
            + "\\b(?:sk-|gsk_|gh[pousr]_|github_pat_|AIza|AKIA|xox[baprs]-)[\\w-]{8,}|"
            + "\\beyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+");
    private static final Pattern EMAIL = Pattern.compile("(?iu)[\\p{L}\\p{N}._%+'-]{1,128}\\s*@\\s*[^\\s,;]+");
    private static final String LABELS = "(?:[\\p{L}\\d-]{1,63}\\.){1,8}";
    private static final Pattern URL = Pattern.compile(
            "(?iu)(?:(?:\\b(?:[a-z][a-z0-9+.-]{0,20}://|www\\.|mailto:|tel:)|//)\\S+"
            + "|\\b" + LABELS + "[\\p{L}]{2,63}(?:[/?#]|:\\d)\\S*)");
    private static final Pattern DOMAIN = Pattern.compile("(?iu)\\b" + LABELS
            + "(?:pl|com|org|io|dev|eu|co|uk|de|test|app|ai|info|me|xyz|cloud|net|invalid|example)\\b");
    // Match namespace roots only on an otherwise ambiguous bare domain, never inside a URL.
    private static final Pattern NAMESPACE = Pattern.compile(
            "(?:javax?\\.(?:net|io)|System\\.(?:IO|Net)|(?i:asp|vb)\\.(?i:net))");
    private static final Pattern PHONE = Pattern.compile(
            "(?<![\\p{L}\\d.])(?:\\+|00)?\\(?\\d(?:[ ()-]{0,4}\\d){6,14}\\)?(?![\\p{L}\\d])"
            + "|\\b\\d{3}\\.\\d{3}\\.\\d{3,4}\\b");

    static OfferAiInput prepare(JobOfferRecord offer, String apiKey) {
        String title = clean(offer.title());
        String description = clean(offer.rawDescription());
        if ((title.isBlank() && description.isBlank()) || title.contains(apiKey) || description.contains(apiKey))
            throw new IllegalArgumentException();
        return new OfferAiInput(limit(title, 256), limit(description, 4000),
                title.length() > 256 || description.length() > 4000);
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        if (raw.length() > 100_000 || UNSAFE.matcher(raw).find()) throw new IllegalArgumentException();
        var body = Jsoup.parseBodyFragment(raw).body();
        body.select("script,style,noscript,template,svg,iframe,object,form,nav,footer,aside,button,"
                + "[hidden],[aria-hidden=true]").remove();
        body.select("[style]").stream().filter(e -> HIDDEN.matcher(e.attr("style")).find())
                .forEach(org.jsoup.nodes.Element::remove);
        String text = Normalizer.normalize(body.text(), Normalizer.Form.NFKC);
        text = FORMAT.matcher(text).replaceAll("");
        text = SPACE.matcher(text).replaceAll(" ").strip();
        if (UNSAFE.matcher(text).find()) throw new IllegalArgumentException();

        // Mask before clipping so a partial token at the boundary cannot escape.
        text = URL.matcher(text).replaceAll("[url]");
        text = EMAIL.matcher(text).replaceAll("[email]");
        text = DOMAIN.matcher(text).replaceAll(match ->
                NAMESPACE.matcher(match.group()).matches() ? match.group() : "[url]");
        text = SECRET.matcher(text).replaceAll("[secret]");
        text = PHONE.matcher(text).replaceAll("[phone]");
        if (text.indexOf('@') >= 0) throw new IllegalArgumentException();
        return text;
    }

    private static String limit(String value, int max) {
        if (value.length() <= max) return value;
        return value.substring(0, Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max);
    }
}
