package com.workdone.backend.common.util;

import com.workdone.backend.common.model.JobOfferRecord;
import org.springframework.stereotype.Component;
import java.util.List;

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

    /**
     * Przygotowuje treść wiadomości dla ofert, które wymagają mojej natychmiastowej uwagi.
     */
    public String buildInstantMessage(JobOfferRecord offer) {
        return """
               🔥 **NOWA DOBRA OFERTA!**
               **%s** @ **%s**
               Zapisane dopasowanie: %s
               Priorytet: %s
               Bieżący tryb: ocena lokalna (tokeny)
               """.formatted(
                offer.title(),
                offer.companyName(),
                formatScore(offer.matchingScore()),
                formatScore(offer.priorityScore())
        ).trim() + (offer.sourceUrl() == null ? "" : "\nLink: " + offer.sourceUrl());
    }

    public static final int MESSAGE_LIMIT = 2000;
    public static final String DIGEST_HEADER = "📋 **ZBIORCZY RAPORT DZIENNY** — bieżący tryb: ocena lokalna\n";

    public String buildDigestMessage(List<JobOfferRecord> offers, String header) {
        var message = new StringBuilder(header);
        offers.forEach(offer -> message.append(digestLine(offer, header)));
        return message.toString();
    }

    public String digestLine(JobOfferRecord offer, String header) {
        var link = offer.sourceUrl() == null ? "" : "<" + offer.sourceUrl() + ">\n";
        int available = MESSAGE_LIMIT - header.length();
        if (link.length() > available - 160) link = "";
        String text = " [Zapisane dopasowanie: %s | Priorytet: %s]\n- %s @ %s".formatted(
                formatScore(offer.matchingScore()), formatScore(offer.priorityScore()), offer.title(), offer.companyName());
        return shorten(text, available - link.length() - 1) + "\n" + link;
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
