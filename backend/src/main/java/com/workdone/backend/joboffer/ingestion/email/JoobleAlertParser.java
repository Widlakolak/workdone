package com.workdone.backend.joboffer.ingestion.email;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

public final class JoobleAlertParser extends EmailAlertParser {
    public static final int VERSION = 1;
    private static final String BASE = "https://pl.jooble.org/away/";
    private static final Pattern OFFER = Pattern.compile(
            "(?i:https://pl[.]jooble[.]org)/away/(-?[1-9][0-9]{0,18})(?:[?#].*)?");
    private static final Pattern UNSAFE = Pattern.compile("(?i)://|www[.]|jooble[.]org|token\\s*(?:=|%3d)");

    public JoobleAlertParser() {
        super("jooble_gmail", VERSION, "subscribe@pl.jooble.org");
    }

    @Override
    int maxAgeDays() { return 7; }

    static Document visibleDocument(String html) {
        var document = Jsoup.parse(html);
        document.select("template, [hidden], amp-list, amp-bind-macro").remove();
        return document;
    }

    @Override
    ParsedCards parseHtml(String html) {
        var links = visibleDocument(html).selectStream("a[href]").limit(MAX_LINKS + 1).toList();
        if (links.size() > MAX_LINKS) return ParsedCards.EMPTY;

        var leads = new LinkedHashMap<String, Lead>();
        var conflicts = new HashSet<String>();
        for (Element link : links) {
            if (!link.is("a[id=job-card-link][href]")) continue;
            String id = jobId(link);
            if (id == null || conflicts.contains(id)) continue;
            var headings = link.select("h2:not([id=salary])");
            if (headings.size() != 1) continue;
            String title = text(headings.getFirst(), 240);
            if (title == null || title.matches("(?iu)(aplikuj|zobacz|sprawdź|przejdź do|pokaż)( ofert[ęy]| ogłoszenie)?[! »›→]*")) continue;

            String company = null;
            String location = null;
            var details = link.select("p[id=company-name]");
            if (details.size() == 1) {
                var names = details.getFirst().select("> strong");
                var places = details.getFirst().selectStream("> span")
                        .filter(span -> !span.text().strip().equals("•")).toList();
                if (names.size() == 1) company = text(names.getFirst(), 160);
                if (places.size() == 1) location = text(places.getFirst(), 160);
            }
            var lead = new Lead(id, BASE + id, title, company, location);
            Lead previous = leads.putIfAbsent(id, lead);
            if (previous != null && !previous.equals(lead)) {
                leads.remove(id);
                conflicts.add(id);
            }
        }
        return new ParsedCards(List.copyOf(leads.values()), conflicts.size());
    }

    private static String jobId(Element link) {
        var match = OFFER.matcher(link.attr("href"));
        return match.matches() ? match.group(1) : null;
    }

    private static String text(Element element, int limit) {
        String value = element.text().strip();
        return value.isEmpty() || value.length() > limit || UNSAFE.matcher(value).find()
                || value.codePoints().anyMatch(Character::isISOControl) ? null : value;
    }
}
