package com.workdone.backend.joboffer.ingestion.rss;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.joboffer.eligibility.Geography;
import com.workdone.backend.joboffer.eligibility.OfferText;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class WwrMapper {
    private static final Pattern HEADQUARTERS = Pattern.compile("(?im)^\\h*headquarters\\h*:\\h*([^\\r\\n]*)");
    private static final Set<String> UNKNOWN = Set.of("unknown", "n/a", "none", "null", "tbd", "nieznana");
    private static final Set<String> PREFIXES = Set.of("we work remotely", "weworkremotely", "wwr",
            "remote", "hiring", "job", "position", "role", "company", "confidential", "https", "http");

    private WwrMapper() {}

    public static JobOfferRecord normalize(JobOfferRecord offer, String feed) {
        String raw = offer.title();
        String title = raw == null ? "" : spaces(raw);
        String company = null;
        int split = title.indexOf(':');
        if (split > 0 && split == title.lastIndexOf(':')) {
            String prefix = title.substring(0, split).strip();
            String role = title.substring(split + 1).strip();
            if (valid(prefix) && valid(role) && !PREFIXES.contains(prefix.toLowerCase(Locale.ROOT))
                    && !prefix.equalsIgnoreCase(role) && !role.startsWith("//")) {
                company = prefix;
                title = role;
            }
        }
        var metadata = new SourceMetadata(null, headquarters(offer.rawDescription()), "REMOTE",
                null, null, null, null, null, null, null, null, new SourceMetadata.WwrListing(feed, raw));
        return offer.withTitle(title).withCompanyName(company).withSourceMetadata(metadata);
    }

    private static String headquarters(String html) {
        var matcher = HEADQUARTERS.matcher(OfferText.text(html));
        String location = null;
        while (matcher.find()) {
            String value = spaces(matcher.group(1)).replaceFirst("(?i)\\s+URL\\s*:.*$", "");
            if (!valid(value) || value.length() > 160 || value.contains(":")
                    || value.matches("(?i)remote|worldwide|anywhere")) continue;
            String normalized = Arrays.stream(value.split("\\s*[,;/|]\\s*"))
                    .filter(part -> !part.isBlank())
                    .map(part -> {
                        String code = Geography.countryCode(part);
                        return code == null ? part : code;
                    }).distinct().collect(Collectors.joining(", "));
            if (location != null && !location.equalsIgnoreCase(normalized)) return null;
            location = normalized;
        }
        return location;
    }

    private static boolean valid(String value) {
        return value.codePoints().anyMatch(Character::isLetter) && !UNKNOWN.contains(value.toLowerCase(Locale.ROOT));
    }

    private static String spaces(String value) {
        return value.replaceAll("(?U)\\s+", " ").strip();
    }
}
