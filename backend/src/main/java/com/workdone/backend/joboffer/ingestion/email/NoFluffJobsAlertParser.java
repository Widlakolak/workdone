package com.workdone.backend.joboffer.ingestion.email;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Extracts incomplete leads from decoded No Fluff Jobs alert HTML. */
public final class NoFluffJobsAlertParser extends EmailAlertParser {

    public static final int VERSION = 2;

    private static final String TITLE = "h1.posting-content__title";
    private static final String TRACKING_HOST = "mail-link.nofluffjobs.com";
    private static final String JOB_HOST = "nofluffjobs.com";
    private static final String JOB_PATH = "/pl/job/";
    private static final int MAX_TRACKING_URL_CHARS = 8192;
    private static final int MAX_DESTINATION_BYTES = 2000;
    private static final int MAX_ENCODED_CHARS = 4 * ((MAX_DESTINATION_BYTES + 2) / 3);
    private static final Pattern CLICK_PATH = Pattern.compile(
            "/click/(?!\\.{1,2}/)[^/]+/([A-Za-z0-9_-]+={0,2})/(?!\\.{1,2}$)[^/]+");
    private static final Pattern LISTING_PATH = Pattern.compile(JOB_PATH + "([A-Za-z0-9][A-Za-z0-9-]{0,254})");

    public NoFluffJobsAlertParser() {
        super("nofluffjobs", VERSION, "notifications@nofluffjobs.com");
    }

    @Override
    ParsedCards parseHtml(String html) {
        var cards = Jsoup.parse(html).selectStream("a[href]:has(" + TITLE + ")").limit(MAX_LINKS + 1).toList();
        if (cards.size() > MAX_LINKS) return ParsedCards.EMPTY;

        var leads = new LinkedHashMap<String, Lead>();
        var conflicts = new HashSet<String>();
        for (Element card : cards) {
            var titles = card.select(TITLE);
            String title = titles.size() == 1 ? boundedText(titles.getFirst(), 240) : null;
            String slug = listingSlug(card.attr("href"));
            if (title == null || slug == null || conflicts.contains(slug)) continue;

            String company = null;
            String location = null;
            var salaries = card.select("div.salary-tech-container");
            if (salaries.size() == 1) {
                Element companyRow = salaries.getFirst().nextElementSibling();
                Element locationRow = companyRow == null ? null : companyRow.nextElementSibling();
                if (isDiv(companyRow) && isDiv(locationRow)) {
                    company = metadata(companyRow);
                    location = metadata(locationRow);
                }
            }
            // The slug names the canonical path and supplies the source-scoped lead key.
            var lead = new Lead(slug, "https://" + JOB_HOST + JOB_PATH + slug, title, company, location);
            Lead previous = leads.putIfAbsent(slug, lead);
            if (previous != null && !previous.equals(lead)) {
                leads.remove(slug);
                conflicts.add(slug);
            }
        }
        return new ParsedCards(List.copyOf(leads.values()), conflicts.size());
    }

    private static String listingSlug(String href) {
        if (href.length() > MAX_TRACKING_URL_CHARS) return null;
        try {
            var wrapper = URI.create(href);
            if (isHttpsHost(wrapper, JOB_HOST)) {
                return href.getBytes(StandardCharsets.UTF_8).length <= MAX_DESTINATION_BYTES
                        ? destinationSlug(wrapper) : null;
            }
            if (!isHttpsHost(wrapper, TRACKING_HOST)) return null;
            var clickPath = CLICK_PATH.matcher(wrapper.getRawPath());
            if (!clickPath.matches() || !CLICK_PATH.matcher(wrapper.getPath()).matches()) return null;

            String encoded = clickPath.group(1);
            if (encoded.length() > MAX_ENCODED_CHARS) return null;
            byte[] decoded = Base64.getUrlDecoder().decode(encoded);
            if (decoded.length > MAX_DESTINATION_BYTES) return null;
            String target = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decoded)).toString();
            return destinationSlug(URI.create(target));
        } catch (IllegalArgumentException | CharacterCodingException ex) {
            return null;
        }
    }

    private static String destinationSlug(URI destination) {
        if (!isHttpsHost(destination, JOB_HOST)
                || destination.toString().codePoints().anyMatch(Character::isISOControl)) return null;
        var path = LISTING_PATH.matcher(destination.getRawPath());
        return path.matches() ? path.group(1) : null;
    }

    private static boolean isHttpsHost(URI uri, String host) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && host.equalsIgnoreCase(uri.getRawAuthority());
    }

    private static boolean isDiv(Element element) {
        return element != null && element.normalName().equals("div");
    }

    private static String metadata(Element row) {
        var spans = row.select("span");
        return spans.size() == 1 ? boundedText(spans.getFirst(), 160) : null;
    }

    private static String boundedText(Element element, int limit) {
        String text = element.text().strip();
        return text.isEmpty() || text.length() > limit || text.codePoints().anyMatch(Character::isISOControl)
                ? null : text;
    }
}
