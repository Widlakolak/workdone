package com.workdone.backend.joboffer.ingestion.email;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

public final class JoobleAlertParser extends EmailAlertParser {
    public static final int VERSION = 1;
    private static final String BASE = "https://pl.jooble.org/away/";
    private static final Pattern OFFER = Pattern.compile(
            "(?i:https://pl[.]jooble[.]org)/away/(-?[1-9][0-9]{0,18})(?:[?#].*)?");
    private static final String COMPANY = ".company, .company-name, .job-company, [itemprop=hiringOrganization]";
    private static final String LOCATION = ".location, .city, .job-location, [itemprop=jobLocation]";
    private static final Pattern UNSAFE = Pattern.compile("(?i)://|www[.]|jooble[.]org|token\\s*(?:=|%3d)");

    public JoobleAlertParser() {
        super("jooble_gmail", VERSION, "subscribe@pl.jooble.org");
    }

    @Override
    int maxAgeDays() { return 7; }

    @Override
    List<Lead> parseHtml(String html) {
        var document = Jsoup.parse(html);
        document.select("template, [hidden], amp-list, amp-bind-macro").remove();
        var links = document.selectStream("a[href]").limit(MAX_LINKS + 1).toList();
        if (links.size() > MAX_LINKS) return List.of();

        var leads = new LinkedHashMap<String, Lead>();
        for (Element link : links) {
            String id = jobId(link);
            if (id == null || leads.containsKey(id)) continue;
            Element heading = link.selectFirst(".job-title, .title, h1, h2, h3, [itemprop=title]");
            String title = text(heading == null ? link : heading, 240);
            if (title == null || title.matches("(?iu)(aplikuj|zobacz|sprawdź|przejdź do|pokaż)( ofert[ęy]| ogłoszenie)?[! »›→]*")) continue;

            Element card = link;
            // Do not borrow fields from a neighbouring listing or a footer.
            for (Element parent : link.parents()) {
                if (parent.is("body, html") || parent.selectStream("a[href]").anyMatch(a -> !id.equals(jobId(a)))) break;
                card = parent;
                if (card.is("article, li, .job-card, .job-item")) break;
            }
            leads.put(id, new Lead(id, BASE + id, title, field(card, COMPANY), field(card, LOCATION)));
        }
        return List.copyOf(leads.values());
    }

    private static String jobId(Element link) {
        var match = OFFER.matcher(link.attr("href"));
        return match.matches() ? match.group(1) : null;
    }

    private static String field(Element card, String selector) {
        var matches = card.select(selector);
        return matches.size() == 1 ? text(matches.getFirst(), 160) : null;
    }

    private static String text(Element element, int limit) {
        String value = element.text().strip();
        return value.isEmpty() || value.length() > limit || UNSAFE.matcher(value).find()
                || value.codePoints().anyMatch(Character::isISOControl) ? null : value;
    }
}
