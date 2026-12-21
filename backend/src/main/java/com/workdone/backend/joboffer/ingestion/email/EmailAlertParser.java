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

    public static final class CompletedAlert {
        private final String providerNamespace;
        private final Outcome outcome;
        private final List<Lead> leads;

        private CompletedAlert(String providerNamespace, Outcome outcome, List<Lead> leads) {
            this.providerNamespace = providerNamespace;
            this.outcome = outcome;
            this.leads = leads;
        }

        public String providerNamespace() { return providerNamespace; }
        public Outcome outcome() { return outcome; }
        public List<Lead> leads() { return leads; }
    }

    /** Use after successful fetch and mailbox checks. Null HTML means unsupported MIME. */
    public final Optional<CompletedAlert> parseCompleted(String senderAddress, String decodedHtml) {
        if (!acceptsSender(senderAddress)) return Optional.empty();
        if (decodedHtml == null || decodedHtml.length() > MAX_HTML_CHARS) {
            return Optional.of(new CompletedAlert(providerNamespace, Outcome.UNSUPPORTED_MIME, List.of()));
        }
        var leads = parseHtml(decodedHtml);
        return Optional.of(new CompletedAlert(providerNamespace, leads.isEmpty() ? Outcome.NO_LEADS : Outcome.PARSED, leads));
    }

    /** Caller must supply the parsed sender address and decoded HTML MIME body. */
    public final List<Lead> parse(String senderAddress, String html) {
        return parseCompleted(senderAddress, html).map(CompletedAlert::leads).orElseGet(List::of);
    }

    abstract List<Lead> parseHtml(String html);
}
