package com.workdone.backend.interaction.discord;

import com.fasterxml.jackson.databind.JsonNode;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.joboffer.manual.ManualOfferException;
import com.workdone.backend.joboffer.manual.ManualOfferRequest;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.JustJoinLeadPreview;
import com.workdone.backend.joboffer.matching.Qualification;
import com.workdone.backend.joboffer.matching.StructuredMatching;
import com.workdone.backend.joboffer.storage.JdbcOfferStore;
import com.workdone.backend.joboffer.storage.ManualOfferImports;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

@Service
@Profile("!test")
class DiscordOfferActions {
    static final String IMPORT_BUTTON = "offer|import";
    static final String IMPORT_FORM = "offer|submit";
    private static final String EDIT = "offer|edit:";
    private static final String COMPLETE = "offer|complete:";
    static final String PENDING = "offer|pending";
    private static final String VIEW = "offer|view:";
    private static final int PAGE_SIZE = 4;
    private static final int URL_LIMIT = 2000;
    private static final int TEXT_LIMIT = 4000;

    private final ManualOfferImports imports;
    private final JdbcOfferStore offers;
    private final StructuredMatching matching;
    private final DiscordOfferWrites writes;
    private final JustJoinLeadPreview justJoinLeads;

    DiscordOfferActions(ManualOfferImports imports, JdbcOfferStore offers, StructuredMatching matching,
                        DiscordOfferWrites writes, JustJoinLeadPreview justJoinLeads) {
        this.imports = imports;
        this.offers = offers;
        this.matching = matching;
        this.writes = writes;
        this.justJoinLeads = justJoinLeads;
    }

    static Map<String, Object> modal(String customId) {
        if (IMPORT_BUTTON.equals(customId)) {
            return modal(IMPORT_FORM, "Importuj ofertę", List.of(input("url", "URL ogłoszenia", 1, URL_LIMIT, false),
                    input("description", "Treść ogłoszenia", 2, TEXT_LIMIT, false)));
        }
        var target = versionedId(customId, EDIT);
        return target == null ? null : modal(COMPLETE + target.id() + ":" + target.version(), "Uzupełnij szkic",
                List.of(input("description", "Pełna treść ogłoszenia", 2, TEXT_LIMIT, true)));
    }

    static boolean isForm(String customId) {
        return IMPORT_FORM.equals(customId) || versionedId(customId, COMPLETE) != null;
    }

    static boolean isRead(String customId) {
        return PENDING.equals(customId) || pendingCursor(customId) != null || versionedId(customId, VIEW) != null
                || JustJoinLeadPreview.DISCORD_ACTION.equals(customId);
    }

    Map<String, Object> submit(String interactionId, String customId, JsonNode components) {
        try {
            var fields = readFields(components);
            ManualOfferImports.Result result;
            if (IMPORT_FORM.equals(customId)) {
                String url = fields.getOrDefault("url", "");
                var request = ManualOfferRequest.fromText(url.isBlank() ? null : url, fields.get("description")).normalize();
                result = writes.once(interactionId, () -> imports.create(request));
            } else {
                if (!fields.keySet().equals(Set.of("description"))) throw invalidForm();
                var target = versionedId(customId, COMPLETE);
                result = writes.once(interactionId, () -> complete(target, fields.get("description")));
            }
            if (result == null) return null;
            if (result.state() == ManualOfferImports.State.DRAFT) {
                String edit = EDIT + result.importId() + ":" + result.draftVersion();
                String status = result.duplicate() ? "Szkic już istnieje." : "Szkic zapisany.";
                return message(status + " Wklej pełniejszą treść ogłoszenia, aby zapisać i ocenić ofertę."
                                + "\nSzkic: `" + result.importId() + "`",
                        List.of(DiscordOfferButtons.row(List.of(DiscordOfferButtons.button(1, "Uzupełnij", edit)))));
            }
            return assessment(result.offerId(), result.offerRevision(),
                    result.duplicate() ? "Oferta już istnieje." : "Oferta zapisana.");
        } catch (ManualOfferException error) {
            return message("Import wymaga uwagi (" + error.getCode() + ").", List.of());
        }
    }

    private ManualOfferImports.Result complete(VersionedId target, String description) {
        if (description.isBlank() || target.version() > Integer.MAX_VALUE) throw invalidForm();
        var detail = imports.get(target.id());
        if (detail.result().state() == ManualOfferImports.State.COMPLETED) return detail.result();
        if (detail.draft() == null) throw ManualOfferException.conflict("IMPORT_CLOSED");
        return imports.complete(target.id(), (int) target.version(), detail.draft().withDescription(description).normalize());
    }

    Map<String, Object> decide(String interactionId, DiscordOfferButtons.Action action, String messageId, String profileChannel) {
        var result = writes.once(interactionId, () -> offers.decideFromDiscord(action.offerId(), action.alias(),
                action.revision(), action.decision(), messageId, profileChannel));
        if (result == null) return null;
        return message(switch (result) {
            case SAVED -> "Zapisano decyzję: " + decisionLabel(action);
            case ALREADY_SAVED -> "Ta decyzja jest już zapisana: " + decisionLabel(action);
            case ALREADY_DECIDED -> "Dla tej oferty zapisano już inną decyzję.";
            case STALE -> "Rewizja na tej karcie jest nieaktualna lub niepotwierdzona. Otwórz aktualną ofertę.";
            case MISSING -> "Oferta jest niedostępna.";
            case FORBIDDEN -> "Brak dostępu do tej akcji w tym kanale.";
        }, List.of());
    }

    Map<String, Object> read(String customId) {
        if (JustJoinLeadPreview.DISCORD_ACTION.equals(customId)) return justJoinLeads.discordMessage();
        var target = versionedId(customId, VIEW);
        if (target != null) return assessment(target.id(), target.version(), "Oferta ręczna");
        var page = offers.manualForDecision(pendingCursor(customId), PAGE_SIZE + 1);
        if (page.isEmpty()) return message("Brak ręcznych ofert do decyzji.", List.of());
        var rows = new ArrayList<Map<String, Object>>();
        for (var entry : page.stream().limit(PAGE_SIZE).toList()) {
            String title = entry.title() == null ? "Oferta " + entry.offerId().toString().substring(0, 8) : entry.title();
            var view = DiscordOfferButtons.button(1, OfferContentBuilder.shorten(title, 80),
                    VIEW + entry.offerId() + ":" + entry.revision());
            rows.add(DiscordOfferButtons.row(List.of(view)));
        }
        if (page.size() > PAGE_SIZE) {
            rows.add(DiscordOfferButtons.row(List.of(DiscordOfferButtons.button(2, "Następne",
                    PENDING + ":" + page.get(PAGE_SIZE - 1).offerId()))));
        }
        return message("Ręczne oferty do decyzji", rows);
    }

    private Map<String, Object> assessment(UUID offerId, long revision, String status) {
        var offer = offers.findRevision(offerId, revision).orElse(null);
        if (offer == null) return message(status + "\nRewizja oferty jest niedostępna.", List.of());

        String summary;
        try {
            summary = matching.previewWithActiveProfile(offer).map(DiscordOfferActions::summarize)
                    .orElse("Ocena czeka na zatwierdzony profil kandydata.");
        } catch (RuntimeException error) {
            summary = "Podgląd oceny jest chwilowo niedostępny.";
        }
        String label = offer.title() == null ? offer.rawDescription() : offer.title();
        String excerpt = label == null ? "" : "\n" + OfferContentBuilder.shorten(label.lines().findFirst().orElse(""), 180)
                .replaceAll("([\\\\`*_~|<>\\[\\]])", "\\\\$1");
        return message(status + excerpt + "\nOferta: `" + offerId + "` · rewizja " + revision + "\n" + summary,
                DiscordOfferButtons.decisions(offerId, revision));
    }

    static String summarize(AssessmentBatch batch) {
        var primary = batch.primary();
        if (primary == null) {
            String status = batch.status() == AssessmentBatch.Status.EXCLUDED
                    ? "Oferta wykluczona." : "Brak profilu pasującego do oferty.";
            return status + "\nProfil główny: brak · Dopasowanie: brak wyniku"
                    + reasons(batch.assessments().stream());
        }
        var q = primary.qualification();
        String qualification = q == null ? "brak oceny" : q.confirmedIncompatibility() ? "potwierdzona niezgodność"
                : q.mandatoryUncertainty() ? "obowiązkowe wymagania do sprawdzenia"
                : "pokrycie dowodami " + Math.round(q.coverage()) + "%";
        return "Dopasowanie: " + (primary.matchingScore() == null ? "brak wyniku" : Math.round(primary.matchingScore()) + "%")
                + "\nProfil główny: " + primary.profile()
                + "\nKwalifikowalność: " + primary.eligibility() + " · Kwalifikacje: " + qualification
                + reasons(Stream.of(primary));
    }

    private static String reasons(Stream<AssessmentBatch.Assessment> assessments) {
        var reasons = assessments.flatMap(a -> Stream.concat(
                        a.findings().stream().sorted(Comparator.comparing(AssessmentBatch.Rule::outcome).reversed())
                                .map(f -> f.reason().name()),
                        Stream.ofNullable(a.qualification()).flatMap(q -> q.findings().stream())
                                .filter(f -> f.state() != Qualification.State.SUPPORTED)
                                .map(Qualification.Finding::reason)))
                .distinct().limit(4).toList();
        return reasons.isEmpty() ? "" : "\nPrzyczyny: " + String.join(", ", reasons);
    }

    private static String decisionLabel(DiscordOfferButtons.Action action) {
        return switch (action.decision()) {
            case APPLIED -> "Aplikowano";
            case REJECTED -> "Odrzucono";
        };
    }

    private static Map<String, String> readFields(JsonNode components) {
        if (!components.isArray() || components.size() > 2) throw invalidForm();
        var fields = new LinkedHashMap<String, String>();
        for (var label : components) {
            if (label.path("type").asInt() != 18) throw invalidForm();
            var input = label.path("component");
            String id = input.path("custom_id").asText();
            String value = input.path("value").textValue();
            int limit = switch (id) {
                case "url" -> URL_LIMIT;
                case "description" -> TEXT_LIMIT;
                default -> throw invalidForm();
            };
            // Discord can omit the value for an optional text input.
            if (input.path("value").isMissingNode() || input.path("value").isNull()) value = "";
            if (input.path("type").asInt() != 4 || value == null || value.length() > limit
                    || fields.putIfAbsent(id, value) != null) throw invalidForm();
        }
        return fields;
    }

    private static ManualOfferException invalidForm() {
        return ManualOfferException.invalid("DISCORD_FORM");
    }

    private static UUID pendingCursor(String customId) {
        if (!customId.startsWith(PENDING + ":")) return null;
        try {
            return UUID.fromString(customId.substring(PENDING.length() + 1));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static VersionedId versionedId(String id, String prefix) {
        if (!id.startsWith(prefix)) return null;
        String[] parts = id.substring(prefix.length()).split(":", -1);
        if (parts.length != 2) return null;
        try {
            UUID uuid = UUID.fromString(parts[0]);
            long version = Long.parseLong(parts[1]);
            return version > 0 && uuid.toString().equals(parts[0]) ? new VersionedId(uuid, version) : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static Map<String, Object> input(String id, String label, int style, int maxLength, boolean required) {
        return Map.of("type", 18, "label", label, "component",
                Map.of("type", 4, "custom_id", id, "style", style, "max_length", maxLength, "required", required));
    }

    private static Map<String, Object> modal(String id, String title, List<Map<String, Object>> components) {
        return Map.of("type", 9, "data", Map.of("custom_id", id, "title", title, "components", components));
    }

    private static Map<String, Object> message(String content, List<Map<String, Object>> components) {
        return Map.of("content", OfferContentBuilder.shorten(content, OfferContentBuilder.MESSAGE_LIMIT),
                "components", components, "allowed_mentions", Map.of("parse", List.of()));
    }

    private record VersionedId(UUID id, long version) {}
}
