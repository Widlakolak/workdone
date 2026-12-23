package com.workdone.backend.interaction.discord;

import com.workdone.backend.joboffer.storage.OfferStore.Decision;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class DiscordOfferButtons {
    private DiscordOfferButtons() {}

    public static List<Map<String, Object>> decisions(UUID offerId, long revision) {
        return List.of(actions(offerId, revision, null, ""));
    }

    public static Map<String, Object> actions(UUID offerId, long revision, String link, String prefix) {
        String target = "id:" + offerId + ":" + revision;
        var buttons = new java.util.ArrayList<Map<String, Object>>();
        buttons.add(button(3, prefix + "Aplikowano", "applied|" + target));
        buttons.add(button(4, prefix + "Odrzuć", "reject|" + target));
        if (link != null && !link.isBlank()) {
            buttons.add(Map.of("type", 2, "style", 5, "label", prefix + "Otwórz ofertę", "url", link));
        }
        return row(buttons);
    }

    static Map<String, Object> row(List<Map<String, Object>> buttons) {
        return Map.of("type", 1, "components", buttons);
    }

    static Map<String, Object> button(int style, String label, String id) {
        return Map.of("type", 2, "style", style, "label", label, "custom_id", id);
    }

    static Action parse(String customId) {
        String[] parts = customId.split("\\|", 2);
        if (parts.length != 2 || parts[1].isBlank()) return null;
        var decision = switch (parts[0].toLowerCase(Locale.ROOT)) {
            case "applied" -> Decision.APPLIED;
            case "reject" -> Decision.REJECTED;
            default -> null;
        };
        if (decision == null) return null;
        if (!parts[1].startsWith("id:")) return new Action(decision, null, null, parts[1]);
        String[] target = parts[1].substring(3).split(":", -1);
        try {
            UUID id = UUID.fromString(target[0]);
            Long revision = target.length == 2 ? Long.valueOf(target[1]) : null;
            if (target.length > 2 || revision != null && revision < 1 || !id.toString().equals(target[0])) return null;
            return new Action(decision, id, revision, null);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    record Action(Decision decision, UUID offerId, Long revision, String alias) {}
}
