package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.SearchProfile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.workdone.backend.joboffer.matching.LeadProfilePreview.Group.PRELIMINARY_INTEREST;

@Service
public class JustJoinLeadPreview {
    public static final String DISCORD_ACTION = "config|just_join_leads";
    private static final int SAMPLE_LIMIT = 100;
    private static final int RESULT_LIMIT = 5;

    private static final String SAMPLE_QUERY = """
            SELECT external_id, canonical_url, title, company, location
            FROM email_alert_lead
            WHERE provider_namespace = 'justjoinit' AND state = 'UNVERIFIED_INCOMPLETE'
            ORDER BY external_id COLLATE "C"
            LIMIT ?
            """;

    private final JdbcTemplate jdbc;
    private final ConfigurationStore configurations;

    public JustJoinLeadPreview(JdbcTemplate jdbc, ConfigurationStore configurations) {
        this.jdbc = jdbc;
        this.configurations = configurations;
    }

    public Map<String, Object> discordMessage() {
        var sample = jdbc.query(SAMPLE_QUERY, (rs, row) -> new Lead(rs.getString("external_id"),
                rs.getString("canonical_url"), rs.getString("title"), rs.getString("company"),
                rs.getString("location")), SAMPLE_LIMIT);
        return discordMessage(sample, activeProfiles(configurations));
    }

    static Map<SearchProfile.Key, SearchProfile.Settings> activeProfiles(ConfigurationStore configurations) {
        var active = configurations.active().revision();
        var configuration = active.configuration();
        var profiles = new EnumMap<SearchProfile.Key, SearchProfile.Settings>(SearchProfile.Key.class);
        configuration.profiles().forEach((key, revision) -> {
            var profile = configurations.profile(key, revision);
            if (profile.settings().enabled()) {
                profiles.put(key, profile.effective(configuration.settings()));
            }
        });
        return Map.copyOf(profiles);
    }

    static Map<String, Object> discordMessage(List<Lead> sample,
                                               Map<SearchProfile.Key, SearchProfile.Settings> profiles) {
        var matches = new ArrayList<Match>();
        for (var lead : sample) {
            var review = LeadProfilePreview.review(lead.title(), profiles);
            if (review.group() == PRELIMINARY_INTEREST) {
                matches.add(new Match(lead, review.profiles()));
                if (matches.size() == RESULT_LIMIT) break;
            }
        }

        String content = "Próbka: do 100 zapisanych leadów Just Join IT, `UNVERIFIED_INCOMPLETE`, "
                + "kolejność rosnąca po `external_id` (COLLATE \"C\"); pokazano maksymalnie 5."
                + "\nbez pełnego opisu, aktualność niezweryfikowana.";
        if (matches.isEmpty()) {
            content += "\nW próbce nie znaleziono leadów z tytułem wskazującym aktywny profil.";
        }

        var embeds = matches.stream().map(match -> {
            var lead = match.lead();
            var profileNames = match.profiles().stream().limit(3)
                    .map(key -> profiles.get(key).displayName()).toList();
            String description = "Firma: " + available(lead.company())
                    + "\nLokalizacja: " + available(lead.location())
                    + "\nPowód: tytuł wskazuje profil " + String.join(", ", profileNames) + "."
                    + "\nbez pełnego opisu, aktualność niezweryfikowana.";
            return Map.<String, Object>of("title", lead.title(), "url", lead.url(), "description", description);
        }).toList();
        return Map.of("content", content, "embeds", embeds, "allowed_mentions", Map.of("parse", List.of()));
    }

    private static String available(String value) {
        return value == null || value.isBlank() ? "brak danych" : value;
    }

    record Lead(String externalId, String url, String title, String company, String location) {}
    private record Match(Lead lead, List<SearchProfile.Key> profiles) {}
}
