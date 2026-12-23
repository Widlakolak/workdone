package com.workdone.backend.common.util;

import com.workdone.backend.common.model.JobOfferRecord;
import org.springframework.stereotype.Component;
import com.fasterxml.jackson.databind.JsonNode;
import com.workdone.backend.joboffer.storage.OfferIdentity;
import com.workdone.backend.joboffer.eligibility.RemunerationParser;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Fabryka tekstu. Formatuje surowe dane o ofertach na ładne wiadomości, 
 * które potem lądują na moim Discordzie.
 */
@Component
public class OfferContentBuilder {

    /**
     * Buduje skróconą, "techniczną" treść oferty do porównania wektorowego. 
     * Skupiam się na kluczowych polach: tytuł, firma, miejsce i opis.
     */
    public String buildTechnicalContent(JobOfferRecord offer) {
        // Dodanie etykiet (Role, Company itp.) pomaga modelowi lepiej "zrozumieć" strukturę.
        // Używamy średnika jako separatora, który jest dobrze rozumiany przez tokenizery.
        return String.format("Role: %s; Company: %s; Location: %s; Description: %s",
                normalize(offer.title()),
                normalize(offer.companyName()),
                normalize(offer.location()),
                cleanDescription(offer.rawDescription())
        );
    }

    private String normalize(String input) {
        if (input == null) return "";
        return input.trim().replaceAll("\\s+", " ");
    }

    private String cleanDescription(String description) {
        if (description == null) return "";
        // Opcjonalnie: Usuwanie tagów HTML, jeśli mogą się pojawić
        String noHtml = description.replaceAll("<[^>]*>", " ");
        return normalize(noHtml);
    }

    public static final int MESSAGE_LIMIT = 2000;
    public static final String DIGEST_HEADER = "**Oferty dnia**\n";
    public static final int DIGEST_DETAILS = 180;

    public static String field(String input, int limit) {
        if (input == null) return "";
        String value = input.replaceAll("[\\p{C}\\s]+", " ").strip();
        if (value.matches("(?i).*(?:@|https?:|www\\.|\\\\|(?:^| )/\\w+/|token[=:]|secret[=:]|password[=:]|"
                + "[0-9a-f]{8}-[0-9a-f-]{27}|(?:\\d[ .()-]?){9}).*")) return "";
        return shorten(value.replaceAll("[*~\u0060|<>]", ""), limit);
    }

    public static String link(String url) {
        if (OfferIdentity.manualCanonicalUrl(url) == null) return "";
        var uri = URI.create(url);
        String decoded = uri.getPath() + "?" + Objects.toString(uri.getQuery(), "");
        if (uri.getFragment() != null || decoded.matches("(?is).*(?:@|/webhooks/|token|password|secret|signature|api[_-]?key|"
                + "[?&](?:key|auth|code|session|email|sig)=|[\\p{C}]).*")) return "";
        return url;
    }

    public static String cv(JsonNode snapshot) {
        if (snapshot == null || snapshot.isNull()) return "";
        String gaps = field(snapshot.path("gaps").asText(""), 90);
        return "CV: " + field(snapshot.path("label").asText("dobór niedostępny"), 78)
                + (gaps.isEmpty() ? "" : " | Braki w CV: " + gaps)
                + (snapshot.path("review").asInt() > 0 ? " | Sprawdź klasyfikację dokumentów" : "");
    }

    public static String evidence(JsonNode assessment, JsonNode requirements) {
        if (assessment == null || requirements == null) return "";
        var labels = new java.util.HashMap<String, String>();
        for (var skill : requirements.path("skills")) {
            var names = new java.util.ArrayList<String>();
            skill.path("alternatives").forEach(name -> names.add(field(name.asText(), 32)));
            labels.put(skill.path("id").asText(), String.join(" lub ", names));
        }
        labels.put("role", "profil stanowiska");
        labels.put("seniority", "poziom");
        for (var item : requirements.path("experience")) {
            int months = item.path("requirement").path("minimumMonths").asInt();
            labels.put(item.path("id").asText(), "doświadczenie" + (months > 0 ? " " + months + " mies." : ""));
        }
        for (var item : requirements.path("degrees")) labels.put(item.path("id").asText(), "wykształcenie");
        for (var item : requirements.path("languages")) {
            labels.put(item.path("id").asText(), "język " + field(item.path("language").asText(), 25));
        }
        var yes = new LinkedHashSet<String>();
        var missing = new LinkedHashSet<String>();
        var verify = new LinkedHashSet<String>();
        for (var item : assessment.path("qualification").path("findings")) {
            var label = labels.get(item.path("requirement").asText());
            if (label == null || label.isBlank()) continue;
            switch (item.path("state").asText()) {
                case "SUPPORTED" -> yes.add(label);
                case "CONTRADICTED" -> missing.add(label);
                default -> verify.add(label);
            }
        }
        var dimensions = Map.of("WORK_MODE", "tryb pracy", "GEOGRAPHY", "lokalizacja", "OFFICE", "biuro",
                "SALARY", "wynagrodzenie", "CONTRACT", "umowa", "SENIORITY", "poziom",
                "RELOCATION", "relokacja", "TIME_ZONE", "strefa czasowa", "PROJECT_ACCESS", "dostęp");
        for (var rule : assessment.path("findings")) {
            var label = dimensions.get(rule.path("dimension").asText());
            if (label != null && (!"ELIGIBLE".equals(rule.path("outcome").asText())
                    || !"CONFIRMED".equals(rule.path("status").asText()))) verify.add(label);
        }
        return line("Potwierdzone", yes) + line("Braki", missing) + line("Sprawdź", verify);
    }

    private static String line(String label, LinkedHashSet<String> fields) {
        return fields.isEmpty() ? "" : "\n" + label + ": " + fields.stream().limit(4).collect(Collectors.joining(", "));
    }

    private static String join(String... fields) {
        return Stream.of(fields).filter(f -> f != null && !f.isBlank()).collect(Collectors.joining(" | "));
    }

    private static String pay(RemunerationParser.Range range) {
        String amount = Objects.equals(range.minimum(), range.maximum()) ? Objects.toString(range.minimum(), "")
                : (range.minimum() == null ? "" : "od " + range.minimum())
                + (range.maximum() == null ? "" : " do " + range.maximum());
        String period = switch (range.period()) {
            case HOURLY -> "za godzinę";
            case MONTHLY -> "miesięcznie";
            case DAILY -> "za dzień";
            case WEEKLY -> "tygodniowo";
            case ANNUAL -> "rocznie";
            case FIXED_PROJECT -> "za projekt";
            case null -> "";
        };
        String basis = switch (range.basis()) {
            case GROSS -> "brutto";
            case NET -> "netto";
            case INVOICE -> "faktura";
            case null -> "";
        };
        String contract = switch (range.contract()) {
            case EMPLOYMENT -> "umowa o pracę";
            case BUSINESS_TO_BUSINESS -> "B2B";
            case CIVIL_CONTRACT -> "umowa cywilnoprawna";
            case FREELANCE -> "freelance";
            case null -> "";
        };
        return join(Boolean.TRUE.equals(range.estimated()) ? "szacunek" : "", amount.strip(),
                field(range.currency(), 8), period, basis, contract);
    }

    private String details(JobOfferRecord offer) {
        var meta = offer.sourceMetadata();
        var parsed = RemunerationParser.parse(offer);
        String pay = parsed.status() == RemunerationParser.Status.INVALID ? "Sprawdź wynagrodzenie"
                : parsed.alternatives().stream().limit(2).map(OfferContentBuilder::pay).collect(Collectors.joining(", "));
        String location = field(offer.location(), 85);
        if (location.isBlank() && meta != null) location = field(meta.candidateLocation(), 85);
        return join(location, meta == null ? "" : field(meta.workMode(), 40),
                meta == null || meta.employmentTypes() == null ? "" : field(String.join(", ", meta.employmentTypes()), 55),
                pay, field(offer.sourcePlatform(), 45), offer.publishedAt() == null ? "" :
                        "Publikacja " + offer.publishedAt().atOffset(java.time.ZoneOffset.UTC).toLocalDate());
    }

    public String buildInstantMessage(JobOfferRecord offer) {
        return render(offer, "", "", "", false);
    }

    public String render(JobOfferRecord offer, String header, String cv, String evidence, boolean digest) {
        return render(offer, header, cv, evidence, digest, false);
    }

    public String render(JobOfferRecord offer, String header, String cv, String evidence, boolean digest,
                         boolean linkButton) {
        String url = link(offer.sourceUrl());
        String tail = url.isEmpty() ? "\nBrak bezpiecznego linku" : digest ? "\n<" + url + ">" : "\nLink: " + url;
        int available = MESSAGE_LIMIT - header.length() - (digest ? 1 : 0);
        if (tail.length() > available - 40) tail = linkButton
                ? "\nLink w przycisku" : "\nNie można otworzyć oferty - za długi link";
        String scores = join(offer.matchingScore() == null ? "" : "Dopasowanie " + formatScore(offer.matchingScore()),
                offer.priorityScore() == null ? "" : "Priorytet " + formatScore(offer.priorityScore()));
        String body = join(field(offer.title(), digest && cv.isBlank() ? MESSAGE_LIMIT : 180), field(offer.companyName(), 90)) + "\n" + scores
                + "\n" + details(offer);
        String extra = (cv.isBlank() ? "" : "\n" + cv) + evidence;
        if (digest) extra = shorten(extra, DIGEST_DETAILS);
        return shorten(body + extra, available - tail.length()) + tail + (digest ? "\n" : "");
    }

    public String buildDigestMessage(List<JobOfferRecord> offers, String header) {
        var message = new StringBuilder(header);
        offers.forEach(offer -> message.append(digestLine(offer, header)));
        return message.toString();
    }

    public String digestLine(JobOfferRecord offer, String header) {
        return render(offer, header, "", "", true);
    }

    public static String shorten(String text, int limit) {
        if (text.length() <= limit) return text;
        int end = limit - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }

    private String formatScore(Double score) {
        return score == null || !Double.isFinite(score) ? "-" : Math.round(score) + " pkt";
    }
}
