package com.workdone.backend.configuration;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static com.workdone.backend.configuration.ConfigurationException.Reason.*;

@Component
@Profile("test")
public class InMemoryConfigurationStore implements ConfigurationStore {
    private final Map<SearchProfile.Key, List<SearchProfile.Revision>> profiles = new EnumMap<>(SearchProfile.Key.class);
    private final List<Revision> revisions = new ArrayList<>();
    private Active active;

    @Override
    public synchronized void bootstrap(Supplier<LegacySettings> defaults) {
        if (active != null) return;
        var firstProfiles = new EnumMap<SearchProfile.Key, Integer>(SearchProfile.Key.class);
        for (var key : SearchProfile.Key.values()) {
            var settings = new SearchProfile.Settings(1, key.name(), false, Preferences.Priority.MEDIUM, List.of(key), null, null);
            profiles.put(key, new ArrayList<>(List.of(new SearchProfile.Revision(key, UUID.randomUUID(), Instant.EPOCH, 1, Instant.EPOCH, settings))));
            firstProfiles.put(key, 1);
        }
        active = new Active(1, create(new Draft(new SettingsSnapshot(1, defaults.get(), Preferences.EMPTY, null), firstProfiles)));
    }

    @Override public synchronized Active active() { return active; }

    @Override
    public synchronized Active updateLegacy(UnaryOperator<LegacySettings> patch, Long expected) {
        if (expected != null && expected != active.activationVersion()) throw new ConfigurationException(CONFLICT);
        var current = active.revision().configuration();
        LegacySettings replacement;
        try {
            replacement = patch.apply(current.settings().legacy());
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException(INVALID, e.getMessage());
        }
        var settings = current.settings().withLegacy(replacement);
        return activate(create(new Draft(settings, current.profiles())).revision(), active.activationVersion());
    }

    @Override
    public synchronized Revision create(Draft draft) {
        draft.profiles().forEach((key, number) -> profile(key, number).effective(draft.settings()));
        var revision = new Revision(revisions.size() + 1, Instant.EPOCH, draft);
        revisions.add(revision);
        return revision;
    }

    @Override
    public synchronized Active activate(int revision, long expected) {
        if (expected != active.activationVersion()) throw new ConfigurationException(CONFLICT);
        active = new Active(expected + 1, revision(revision));
        return active;
    }

    @Override
    public synchronized Revision revision(int revision) {
        if (revision < 1 || revision > revisions.size()) throw new ConfigurationException(NOT_FOUND);
        return revisions.get(revision - 1);
    }

    @Override
    public synchronized List<RevisionSummary> history(int limit, int before) {
        if (limit < 1 || limit > 50 || before < 1) throw Preferences.invalid();
        return revisions.reversed().stream().filter(revision -> revision.revision() < before).limit(limit)
                .map(revision -> new RevisionSummary(revision.revision(), revision.createdAt())).toList();
    }

    @Override
    public synchronized List<SearchProfile.Revision> profiles() {
        return profiles.values().stream().map(List::getLast).toList();
    }

    @Override
    public synchronized SearchProfile.Revision profile(SearchProfile.Key key, int revision) {
        var matches = profiles.get(key);
        if (matches == null || revision < 1 || revision > matches.size()) throw new ConfigurationException(NOT_FOUND);
        return matches.get(revision - 1);
    }

    @Override
    public synchronized SearchProfile.Revision createProfile(SearchProfile.Key key, SearchProfile.NewRevision draft) {
        var entries = profiles.get(key);
        var latest = entries.getLast();
        if (latest.revision() != draft.expectedLatestRevision()) throw new ConfigurationException(CONFLICT);
        var result = new SearchProfile.Revision(key, latest.id(), latest.profileCreatedAt(), latest.revision() + 1, Instant.EPOCH, draft.settings());
        entries.add(result);
        return result;
    }
}
