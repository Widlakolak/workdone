package com.workdone.backend.joboffer.ingestion.email;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Extracts incomplete leads from decoded LinkedIn job alert HTML. */
public final class LinkedInJobAlertParser {

    public static final int VERSION = 1;

    private static final String CARD = "[data-test-id=job-card], [data-test-id=featured-saved-job-job-card], "
            + "[data-test-id^=other-saved-jobs-job-card-]";
    private static final String TITLE = "a.text-md.leading-regular.text-color-brand[href]";
    private static final String METADATA = "p.text-system-gray-100.text-sm";
    private static final Pattern PATH = Pattern.compile("/comm/jobs/view/([0-9]{1,255})/?");
    private static final int MAX_HTML_CHARS = 256 * 1024;
    private static final int MAX_LINKS = 100;

    public record Lead(String externalId, String sourceUrl, String title, String company, String location) {}
    public enum Outcome { PARSED, NO_LEADS, UNSUPPORTED_MIME }
    public record CompletedAlert(Outcome outcome, List<Lead> leads) {}

    public Optional<CompletedAlert> parseCompleted(String senderAddress, String decodedHtml) {
        if (!"jobs-noreply@linkedin.com".equalsIgnoreCase(senderAddress)
                && !"jobalerts-noreply@linkedin.com".equalsIgnoreCase(senderAddress)) return Optional.empty();
        if (decodedHtml == null || decodedHtml.length() > MAX_HTML_CHARS) {
            return Optional.of(new CompletedAlert(Outcome.UNSUPPORTED_MIME, List.of()));
        }
        var leads = parseHtml(decodedHtml);
        return Optional.of(new CompletedAlert(leads.isEmpty() ? Outcome.NO_LEADS : Outcome.PARSED, leads));
    }

    public List<Lead> parse(String senderAddress, String html) {
        return parseCompleted(senderAddress, html).map(CompletedAlert::leads).orElseGet(List::of);
    }

    private List<Lead> parseHtml(String html) {
        var links = Jsoup.parse(html).selectStream(TITLE)
                .filter(link -> link.closest(CARD) != null).limit(MAX_LINKS + 1).toList();
        if (links.size() > MAX_LINKS) return List.of();

        var leads = new LinkedHashMap<String, Lead>();
        var conflicts = new HashSet<String>();
        for (Element link : links) {
            String id = listingId(link.attr("href"));
            String title = boundedText(link.text(), 240);
            if (id == null || title == null || conflicts.contains(id)) continue;

            Element card = link.closest(CARD);
            var paragraphs = card.selectStream(METADATA)
                    .filter(p -> p.closest(CARD) == card).limit(2).toList();
            String company = null;
            String location = null;
            if (paragraphs.size() == 1) {
                String[] fields = paragraphs.getFirst().text().split("·", -1);
                if (fields.length == 2) {
                    company = boundedText(fields[0], 160);
                    location = boundedText(fields[1], 160);
                }
            }
            var lead = new Lead(id, "https://www.linkedin.com/jobs/view/" + id, title, company, location);
            Lead previous = leads.putIfAbsent(id, lead);
            if (previous != null && !previous.equals(lead)) {
                leads.remove(id);
                conflicts.add(id);
            }
        }
        return List.copyOf(leads.values());
    }

    private static String listingId(String href) {
        if (href.length() > 8192) return null;
        try {
            var uri = URI.create(href);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"www.linkedin.com".equalsIgnoreCase(uri.getRawAuthority())) return null;
            var match = PATH.matcher(uri.getRawPath());
            return match.matches() ? match.group(1) : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String boundedText(String value, int limit) {
        String text = value.strip();
        return text.isEmpty() || text.length() > limit || text.codePoints().anyMatch(Character::isISOControl)
                ? null : text;
    }
}
