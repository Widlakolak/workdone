package com.workdone.backend.joboffer.ingestion.email;

import java.util.List;
import java.util.Optional;

/** Source metadata and common outcomes for offline alert parsers. */
public abstract class EmailAlertParser {
    private static final int MAX_HTML_CHARS = 256 * 1024;
    static final int MAX_LINKS = 100;

    private final String providerNamespace;
    private final int version;
    private final List<String> senders;

    EmailAlertParser(String providerNamespace, int version, String... senders) {
        this.providerNamespace = providerNamespace;
        this.version = version;
        this.senders = List.of(senders);
    }

    final String providerNamespace() { return providerNamespace; }
    int maxAgeDays() { return 0; }
    final int version() { return version; }
    final List<String> senders() { return senders; }

    final boolean acceptsSender(String address) {
        return address != null && address.chars().allMatch(c -> c < 128)
                && senders.stream().anyMatch(sender -> sender.equalsIgnoreCase(address));
    }

    public record Lead(String externalId, String sourceUrl, String title, String company, String location) {}

    public enum Outcome { PARSED, NO_LEADS, UNSUPPORTED_MIME }

    public enum Format { INDEED_TITLE, LINKEDIN_CARD, NFJ_POSTING, JUSTJOIN_OFFER, JOOBLE_OFFER, UNKNOWN }

    private Format format(String html) {
        var document = "jooble_gmail".equals(providerNamespace)
                ? JoobleAlertParser.visibleDocument(html) : org.jsoup.Jsoup.parse(html);
        return switch (providerNamespace) {
            case "indeed" -> document.selectFirst("h2 > a.strong-text-link[href]") != null
                    ? Format.INDEED_TITLE : Format.UNKNOWN;
            case "linkedin" -> document.selectFirst(LinkedInJobAlertParser.CARD) != null
                    ? Format.LINKEDIN_CARD : Format.UNKNOWN;
            case "nofluffjobs" -> document.selectFirst("a[href]:has(h1.posting-content__title)") != null
                    ? Format.NFJ_POSTING : Format.UNKNOWN;
            case "justjoinit" -> document.selectFirst("a[href]:has(p.offer-title)") != null
                    ? Format.JUSTJOIN_OFFER : Format.UNKNOWN;
            case "jooble_gmail" -> document.selectFirst("a[href]:has(h2):has(p[id=company-name])") != null
                    ? Format.JOOBLE_OFFER : Format.UNKNOWN;
            default -> Format.UNKNOWN;
        };
    }

    public static final class CompletedAlert {
        private final String providerNamespace;
        private final Outcome outcome;
        private final ParsedCards cards;

        private final Format noLeadsFormat;
        private final java.time.Instant receivedAt;

        public java.time.Instant receivedAt() { return receivedAt; }

        CompletedAlert received(java.time.Instant date) {
            return new CompletedAlert(providerNamespace, outcome, cards, noLeadsFormat, date);
        }

        public Format noLeadsFormat() { return noLeadsFormat; }

        private CompletedAlert(String providerNamespace, Outcome outcome, ParsedCards cards, Format noLeadsFormat) {
            this(providerNamespace, outcome, cards, noLeadsFormat, null);
        }

        private CompletedAlert(String providerNamespace, Outcome outcome, ParsedCards cards, Format noLeadsFormat,
                               java.time.Instant receivedAt) {
            this.receivedAt = receivedAt;
            this.noLeadsFormat = noLeadsFormat;
            this.providerNamespace = providerNamespace;
            this.outcome = outcome;
            this.cards = cards;
        }

        public String providerNamespace() { return providerNamespace; }
        public Outcome outcome() { return outcome; }
        public List<Lead> leads() { return cards.leads(); }
        public int internalConflicts() { return cards.internalConflicts(); }
    }

    /** Use after successful fetch and mailbox checks. Null HTML means unsupported MIME. */
    public final Optional<CompletedAlert> parseCompleted(String senderAddress, String decodedHtml) {
        if (!acceptsSender(senderAddress)) return Optional.empty();
        if (decodedHtml == null || decodedHtml.length() > MAX_HTML_CHARS) {
            return Optional.of(new CompletedAlert(providerNamespace, Outcome.UNSUPPORTED_MIME, ParsedCards.EMPTY, null));
        }
        var cards = parseHtml(decodedHtml);
        return Optional.of(new CompletedAlert(providerNamespace, cards.leads().isEmpty() ? Outcome.NO_LEADS : Outcome.PARSED,
                cards, cards.leads().isEmpty() ? format(decodedHtml) : null));
    }

    /** Caller must supply the parsed sender address and decoded HTML MIME body. */
    public final List<Lead> parse(String senderAddress, String html) {
        return parseCompleted(senderAddress, html).map(CompletedAlert::leads).orElseGet(List::of);
    }

    record ParsedCards(List<Lead> leads, int internalConflicts) {
        static final ParsedCards EMPTY = new ParsedCards(List.of(), 0);
    }

    abstract ParsedCards parseHtml(String html);
}
