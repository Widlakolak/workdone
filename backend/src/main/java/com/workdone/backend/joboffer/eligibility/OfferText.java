package com.workdone.backend.joboffer.eligibility;

import org.springframework.web.util.HtmlUtils;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class OfferText {
    private static final int DESCRIPTION_LIMIT = 24_000;
    private static final int ENCODED_HTML_LIMIT = 256 * 1024;
    private static final int LINE_LIMIT = 180;
    private static final int LINE_LENGTH_LIMIT = 800;
    private static final Pattern BREAK = Pattern.compile("(?i)<(?:br\\s*/?|/?(?:p|li|div|tr|h[1-6]))(?:\\s[^<>]{0,256})?>");
    private static final Pattern TAG = Pattern.compile("<[^<>]{1,256}>");
    private static final Pattern HTML = Pattern.compile(
            "(?is)<!--.*?(?:-->|\\z)|<(script|style|template|footer)\\b[^<>]*>.*?(?:</\\1\\s*>|\\z)"
            + "|<(/?)([a-z][a-z0-9:-]*)(?=[\\s/>])(?:[^<>\"']++|\"[^\"]*+\"|'[^']*+')*+>");
    private static final Set<String> BLOCKS = Set.of("article", "aside", "blockquote", "br", "div", "dl", "dt", "dd",
            "header", "hr", "li", "main", "ol", "p", "pre", "section", "table", "tbody", "thead", "tfoot", "tr", "ul");
    private static final Pattern SENTENCES = Pattern.compile(
            "(?iu)(?<=[.!?…])(?<!\\b(?:ds|np|nr|min|maks|ok|ang|tzw|tj|dr|mgr|e\\.g|i\\.e|m\\.in)[.])[\\p{Z}\\t ]+"
            + "|[•●]\\h*|;\\s*(?!\\s|(?:or|and|lub|albo|oraz|i)\\b)");
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\t ]+");
    private static final Pattern CELL_SPACES = Pattern.compile("\\p{Z}+");
    private static final Pattern NUMBERING = Pattern.compile("^(\\s*[-*•#]*\\s*)(?:\\d{1,2}|[ivxIVX]{1,5})[.)]\\s+");
    private static final String CONNECTOR = "and\\s*/\\s*or|or|lub|albo|badz";
    private static final Pattern ALTERNATIVE_PREFIX = Pattern.compile("(?iu)^(?:" + CONNECTOR + ")\\s+");
    private static final Pattern ALTERNATIVE_SUFFIX = Pattern.compile("(?iu)\\b(?:" + CONNECTOR + ")$");
    private static final String HTML_HEADING = "\u0001";

    public enum TextLimit { DESCRIPTION_LENGTH, LINE_COUNT, LINE_LENGTH }
    public record Line(String text, boolean heading, boolean omitted) {}
    public record Document(List<Line> lines, Set<TextLimit> limits, boolean footerAgentInstruction) {}

    private OfferText() {}

    static String bounded(String input, int limit) {
        if (input == null) return "";
        return input.substring(0, Math.min(input.length(), limit)).replaceAll("[\\p{Cc}&&[^\\n\\t]]", " ").strip();
    }

    public static String text(String input) {
        var limited = bounded(input, DESCRIPTION_LIMIT);
        return HtmlUtils.htmlUnescape(TAG.matcher(BREAK.matcher(limited).replaceAll("\n")).replaceAll(" "))
                .replace('\u00a0', ' ').replace('\u202f', ' ');
    }

    static String eligibilityText(String input) {
        var result = new ArrayList<String>();
        var document = requirements(input);
        for (var line : document.lines()) {
            var statement = RequirementSections.unlabel(line.text());
            if (RequirementSections.agentInstruction(fold(statement))) break;
            // Preserve the boundary of an omitted line so adjacent facts cannot be joined.
            result.add(line.omitted() ? "\uFFFD" : statement);
        }
        return String.join("\n", result);
    }

    /** Bounded text for role and requirement extraction. HTML heading boundaries survive normalization. */
    public static Document requirements(String input) {
        var limits = EnumSet.noneOf(TextLimit.class);
        var source = input == null ? "" : input;
        if (source.length() > DESCRIPTION_LIMIT) {
            limits.add(TextLimit.DESCRIPTION_LENGTH);
            source = source.substring(0, DESCRIPTION_LIMIT);
        }
        var plain = new StringBuilder();
        var tags = HTML.matcher(source);
        int cursor = 0;
        boolean footerAgentInstruction = false;
        while (tags.find()) {
            plain.append(decoded(source.substring(cursor, tags.start())));
            cursor = tags.end();
            if ("footer".equalsIgnoreCase(tags.group(1))) {
                plain.append('\n').append(HTML_HEADING).append("Footer\n");
                // Footer contents cannot become requirements, but visible instructions still invalidate a claimed body role.
                footerAgentInstruction |= RequirementSections.agentInstruction(fold(text(tags.group())).replaceAll("\\s+", " "));
            }
            if (tags.group(3) == null) continue;
            var tag = tags.group(3).toLowerCase(Locale.ROOT);
            if (tag.matches("h[1-6]")) plain.append(tags.group(2).isEmpty() ? "\n" + HTML_HEADING : "\n");
            else if (BLOCKS.contains(tag)) plain.append('\n');
            else if (Set.of("td", "th").contains(tag) && !tags.group(2).isEmpty()) plain.append('\t');
        }
        plain.append(decoded(source.substring(cursor)));
        // A cut-off description cannot establish a requirement from its unfinished last block.
        if (limits.contains(TextLimit.DESCRIPTION_LENGTH)) plain.setLength(plain.lastIndexOf("\n") + 1);
        var fragments = new ArrayList<Line>();
        for (String block : plain.toString().split("\\R")) {
            boolean heading = block.startsWith(HTML_HEADING);
            String value = (heading ? block.substring(1) : block).strip();
            if (value.isBlank()) continue;
            value = NUMBERING.matcher(value).replaceFirst("$1");
            var statements = heading ? new String[]{value} : SENTENCES.split(value);
            for (String statement : statements) {
                // Keep internal tabs for label/value cells while normalizing other horizontal space.
                String content = CELL_SPACES.matcher(statement).replaceAll(" ").strip();
                if (!content.isEmpty()) fragments.add(new Line(content, heading, false));
            }
        }
        var lines = new ArrayList<Line>();
        for (int i = 0; i < fragments.size(); i++) {
            var first = fragments.get(i);
            var statement = new StringBuilder(first.text());
            int depth = parentheses(first.text());
            while (i + 1 < fragments.size() && (continued(fragments.get(i), fragments.get(i + 1))
                    || depth > 0 && !first.heading() && RequirementSections.heading(fragments.get(i + 1)) == null)) {
                String next = fragments.get(++i).text();
                depth += parentheses(next);
                statement.append(' ').append(next);
            }
            boolean omitted = SPACES.matcher(statement).replaceAll(" ").length() > LINE_LENGTH_LIMIT;
            var line = new Line(omitted ? "" : statement.toString(), first.heading(), omitted);
            if (!omitted && !lines.isEmpty() && lines.getLast().equals(line)) continue;
            if (lines.size() == LINE_LIMIT) {
                limits.add(TextLimit.LINE_COUNT);
                break;
            }
            if (omitted) limits.add(TextLimit.LINE_LENGTH);
            lines.add(line);
        }
        return new Document(List.copyOf(lines), Collections.unmodifiableSet(limits), footerAgentInstruction);
    }

    private static int parentheses(String text) {
        return text.chars().map(c -> c == '(' ? 1 : c == ')' ? -1 : 0).sum();
    }

    private static boolean continued(Line previous, Line next) {
        if (previous.heading() || RequirementSections.heading(next) != null) return false;
        String nextText = fold(RequirementSections.unlabel(next.text()));
        return ALTERNATIVE_PREFIX.matcher(nextText).find()
                || ALTERNATIVE_SUFFIX.matcher(fold(previous.text())).find();
    }

    private static String decoded(String text) {
        return HtmlUtils.htmlUnescape(text.replace("&apos;", "&#39;"))
                .replaceAll("[\\p{Cc}&&[^\\r\\n\\t]]", " ");
    }

    public static String externalDescription(String input) {
        var limited = bounded(input, 24_000);
        var cleaned = limited.replaceAll("(?is)<(script|style)\\b[^<>]*>.*?(?:</\\1\\s*>|\\z)", "");
        return redact(text(cleaned));
    }

    /** Greenhouse escapes the entire HTML fragment in addition to entities in text nodes. */
    public static String escapedHtmlDescription(String input) {
        if (input == null || input.length() > ENCODED_HTML_LIMIT) return null;
        var source = HtmlUtils.htmlUnescape(input);
        var tags = HTML.matcher(source);
        var plain = new StringBuilder();
        int cursor = 0;
        while (tags.find()) {
            plain.append(decoded(source.substring(cursor, tags.start())));
            cursor = tags.end();
            String name = tags.group(3);
            if (name == null) continue;
            String tag = name.toLowerCase(Locale.ROOT);
            if (BLOCKS.contains(tag) || tag.matches("h[1-6]")) plain.append('\n');
            else if (tag.equals("td") || tag.equals("th")) plain.append('\t');
        }
        plain.append(decoded(source.substring(cursor)));
        var visible = plain.toString().replace('\u00a0', ' ').replace('\u202f', ' ')
                .lines().map(String::strip).filter(line -> !line.isEmpty())
                .collect(java.util.stream.Collectors.joining("\n"));
        // Never promote a partial sentence (e.g. before a negation) to a requirement.
        if (visible.length() > DESCRIPTION_LIMIT) {
            int end = visible.lastIndexOf('\n', DESCRIPTION_LIMIT);
            visible = end < 0 ? "" : visible.substring(0, end);
        }
        return redact(visible);
    }

    private static String redact(String text) {
        var plain = text.replaceAll("[\\p{Cs}\\p{Cc}&&[^\\n\\t]]", " ")
                .replaceAll("(?iuU)[\\p{L}\\p{N}._%+-]+@[\\p{L}\\p{N}.-]+\\.[\\p{L}]{2,}", "[…]")
                .replaceAll("(?iu)\\b(?:phone|telefon|tel)\\.?\\h*:\\h*\\+?\\d[\\d\\h().-]{5,}\\d", "[…]")
                .strip();
        return plain.isEmpty() ? null : plain;
    }

    public static Optional<String> matchedTitleExclusion(String title, List<String> exclusions) {
        if (exclusions == null || exclusions.isEmpty()) return Optional.empty();
        String normalized = fold(bounded(title, 240));
        return exclusions.stream().filter(term -> contains(normalized, fold(term))).findFirst();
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
