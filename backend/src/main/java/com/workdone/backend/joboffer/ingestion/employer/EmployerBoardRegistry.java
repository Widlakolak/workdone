package com.workdone.backend.joboffer.ingestion.employer;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

record EmployerBoardRegistry(int configured, int enabled, int disabled, int unconfirmed, int invalid, List<Board> ready) {
    private static final int MAX_BOARDS = 24;
    private static final Set<String> FIELDS = Set.of("key", "ats", "employer", "slug", "region",
            "enabled", "accessConfirmed", "pollIntervalMinutes", "maxResults");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    EmployerBoardRegistry {
        ready = List.copyOf(ready);
    }

    enum Ats { GREENHOUSE, LEVER, ASHBY }
    enum Region { GLOBAL, EU }
    enum Origin { GREENHOUSE, LEVER_GLOBAL, LEVER_EU, ASHBY }

    record Board(String key, Ats ats, String employer, String slug, Region region, boolean enabled,
                 boolean confirmed, int intervalMinutes, int limit) {
        Origin origin() {
            return switch (ats) {
                case GREENHOUSE -> Origin.GREENHOUSE;
                case LEVER -> region == Region.EU ? Origin.LEVER_EU : Origin.LEVER_GLOBAL;
                case ASHBY -> Origin.ASHBY;
            };
        }

        String identity() {
            return origin().name().toLowerCase(Locale.ROOT) + ":" + slug.toLowerCase(Locale.ROOT);
        }
    }

    static EmployerBoardRegistry parse(String raw) {
        if (raw == null || raw.isBlank()) return new EmployerBoardRegistry(0, 0, 0, 0, 0, List.of());
        if (raw.length() > 16_384) return invalidRegistry(0);
        JsonNode root;
        try {
            root = JSON.readTree(raw);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return invalidRegistry(0);
        }
        if (root == null || !root.isArray()) return invalidRegistry(0);
        if (root.size() > MAX_BOARDS) return invalidRegistry(root.size());

        var boards = new ArrayList<Board>();
        var keys = new HashMap<String, Integer>();
        var identities = new HashMap<String, Integer>();
        for (var entry : root) {
            try {
                Board board = board(entry);
                boards.add(board);
                keys.merge(board.key(), 1, Integer::sum);
                identities.merge(board.identity(), 1, Integer::sum);
            } catch (IllegalArgumentException ignored) {
                // Szczegóły wartości wejściowych mogą zawierać dane właściciela.
            }
        }
        int invalid = root.size() - boards.size();
        int disabled = 0;
        int unconfirmed = 0;
        var ready = new ArrayList<Board>();
        for (var board : boards) {
            if (keys.get(board.key()) > 1 || identities.get(board.identity()) > 1) invalid++;
            else if (!board.enabled()) disabled++;
            else if (!board.confirmed()) unconfirmed++;
            else ready.add(board);
        }
        return new EmployerBoardRegistry(root.size(), ready.size() + unconfirmed, disabled, unconfirmed, invalid, ready);
    }

    private static EmployerBoardRegistry invalidRegistry(int configured) {
        return new EmployerBoardRegistry(configured, 0, 0, 0, Math.max(1, configured), List.of());
    }

    private static Board board(JsonNode node) {
        if (!node.isObject() || !FIELDS.containsAll(node.properties().stream().map(java.util.Map.Entry::getKey).toList()))
            throw new IllegalArgumentException();
        String key = text(node, "key", "[a-z0-9][a-z0-9_-]{0,47}");
        String slug = text(node, "slug", "[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
        String name = text(node, "employer", "[^\\p{C}]{1,120}").strip();
        if (name.isEmpty()) throw new IllegalArgumentException();
        Ats ats = Ats.valueOf(text(node, "ats", "[A-Z_]{1,12}"));
        Region region = null;
        if (ats == Ats.LEVER) {
            region = node.has("region") ? Region.valueOf(text(node, "region", "[A-Z]{1,8}")) : Region.GLOBAL;
        } else if (node.has("region")) throw new IllegalArgumentException();
        return new Board(key, ats, name, slug, region, flag(node, "enabled"), flag(node, "accessConfirmed"),
                number(node, "pollIntervalMinutes", 120, 120, Integer.MAX_VALUE),
                number(node, "maxResults", 50, 1, 50));
    }

    private static String text(JsonNode node, String field, String pattern) {
        var value = node.path(field).textValue();
        if (value == null || !value.matches(pattern)) throw new IllegalArgumentException();
        return value;
    }

    private static boolean flag(JsonNode node, String field) {
        if (!node.has(field)) return false;
        if (!node.get(field).isBoolean()) throw new IllegalArgumentException();
        return node.get(field).booleanValue();
    }

    private static int number(JsonNode node, String field, int fallback, int min, int max) {
        if (!node.has(field)) return fallback;
        var value = node.get(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max)
            throw new IllegalArgumentException();
        return value.intValue();
    }
}
