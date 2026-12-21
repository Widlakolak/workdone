package com.workdone.backend.joboffer.ingestion.email;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Extracts incomplete leads from decoded Just Join IT alert HTML. */
public final class JustJoinItAlertParser extends EmailAlertParser {

    public static final int VERSION = 1;

    private static final String TITLE = "p.offer-title";
    private static final String JOB_HOST = "justjoin.it";
    private static final String JOB_PATH = "/job-offer/";
    private static final int MAX_URL_BYTES = 2000;
    private static final Pattern LISTING_PATH = Pattern.compile(JOB_PATH + "([A-Za-z0-9][A-Za-z0-9-]{0,254})");

    public JustJoinItAlertParser() {
        super("justjoinit", VERSION, "no-reply@justjoin.it", "jobs@hello.justjoin.it");
    }

    @Override
    ParsedCards parseHtml(String html) {
        var cards = Jsoup.parse(html).selectStream("a[href]:has(" + TITLE + ")").limit(MAX_LINKS + 1).toList();
        if (cards.size() > MAX_LINKS) return ParsedCards.EMPTY;

        var leads = new LinkedHashMap<String, Lead>();
        var conflicts = new HashSet<String>();
        for (Element card : cards) {
            String title = boundedText(card, TITLE, 240);
            String slug = listingSlug(card.attr("href"));
            if (title == null || slug == null || conflicts.contains(slug)) continue;

            var lead = new Lead(slug, "https://" + JOB_HOST + JOB_PATH + slug, title,
                    boundedText(card, "p.company-name", 160), boundedText(card, "p.company-city", 160));
            Lead previous = leads.putIfAbsent(slug, lead);
            if (previous != null && !previous.equals(lead)) {
                leads.remove(slug);
                conflicts.add(slug);
            }
        }
        return new ParsedCards(List.copyOf(leads.values()), conflicts.size());
    }

    private static String listingSlug(String href) {
        if (href.length() > MAX_URL_BYTES || href.getBytes(StandardCharsets.UTF_8).length > MAX_URL_BYTES
                || href.codePoints().anyMatch(Character::isISOControl)) return null;
        try {
            var uri = URI.create(href);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || !JOB_HOST.equalsIgnoreCase(uri.getRawAuthority())) return null;
            var path = LISTING_PATH.matcher(uri.getRawPath());
            return path.matches() ? path.group(1) : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String boundedText(Element card, String selector, int limit) {
        var elements = card.select(selector);
        if (elements.size() != 1) return null;
        String text = elements.getFirst().text().strip();
        return text.isEmpty() || text.length() > limit || text.codePoints().anyMatch(Character::isISOControl)
                ? null : text;
    }
}
