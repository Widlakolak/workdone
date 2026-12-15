package com.workdone.backend.joboffer.ingestion.email;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Extracts incomplete leads from the Polish Indeed Job Alert HTML template.
 * Does not perform I/O, create offers, infer qualifications or trigger notifications.
 */
public final class IndeedJobAlertParser {

    private static final String SENDER = "donotreply@jobalert.indeed.com";
    private static final int MAX_HTML_CHARS = 256 * 1024;
    private static final int MAX_LINKS = 100;

    public record Lead(String externalId, String sourceUrl, String title, String company, String location) {}

    /** Caller must supply the parsed sender address and decoded HTML MIME body. */
    public List<Lead> parse(String senderAddress, String html) {
        if (!SENDER.equalsIgnoreCase(senderAddress) || html == null || html.length() > MAX_HTML_CHARS) {
            return List.of();
        }
        var links = Jsoup.parse(html).select("h2 > a.strong-text-link[href]");
        if (links.size() > MAX_LINKS) return List.of();

        var leads = new LinkedHashMap<String, Lead>();
        var conflicts = new HashSet<String>();
        for (Element link : links) {
            String id = IndeedListingLink.jobKey(link.attr("href"));
            String title = boundedText(link, 240);
            if (id == null || title == null || conflicts.contains(id)) continue;

            String company = null;
            String location = null;
            Element titleRow = link.closest("tr");
            Element metadataRow = titleRow == null ? null : titleRow.nextElementSibling();
            if (metadataRow != null && metadataRow.normalName().equals("tr")
                    && metadataRow.select("h2, a[href]").isEmpty()) {
                var fields = metadataRow.select("p");
                // Observed template: the row directly after the title has two paragraphs.
                // Any other layout is left unknown, not guessed from surrounding prose.
                if (fields.size() == 2) {
                    company = boundedText(fields.get(0), 160);
                    location = boundedText(fields.get(1), 160);
                }
            }

            var lead = new Lead(id, IndeedListingLink.canonicalUrl(id), title, company, location);
            Lead previous = leads.putIfAbsent(id, lead);
            if (previous != null && !previous.equals(lead)) {
                leads.remove(id);
                conflicts.add(id);
            }
        }
        return List.copyOf(new ArrayList<>(leads.values()));
    }

    private static String boundedText(Element element, int maxLength) {
        String text = element.text().strip();
        return text.isEmpty() || text.length() > maxLength || text.codePoints().anyMatch(Character::isISOControl)
                ? null : text;
    }
}
