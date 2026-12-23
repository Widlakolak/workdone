package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.NotificationRecommendation;
import com.workdone.backend.common.util.OfferContentBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.notification.DiscordDestination;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.workdone.backend.configuration.NotificationSettings.MAX_OFFERS;
import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.*;

@Repository
@Profile("!test")
public class JdbcOfferStore implements OfferStore {
    private static final long IDENTITY_LOCK = 0x574F524B444F4E45L;
    private static final String ROUTING_ALLOWED = """
            AND (
                l.current_assessment_batch_id IS NULL
                AND NOT EXISTS (
                    SELECT 1 FROM active_configuration a JOIN configuration_revision c ON c.revision=a.revision
                    WHERE a.singleton AND c.settings->>'matchingMode'='STRUCTURED_V1'
                )
                AND CASE ?::text
                  WHEN 'LEGACY_FALLBACK' THEN l.recommendation_band IN ('INSTANT', 'DIGEST')
                  WHEN 'DIGEST' THEN l.recommendation_band='DIGEST'
                  WHEN 'INSTANT' THEN l.recommendation_band='INSTANT'
                  WHEN 'PENDING' THEN l.recommendation_band IN ('INSTANT', 'DIGEST', 'TRACKING')
                  ELSE FALSE END
                OR EXISTS (
                    SELECT 1 FROM offer_assessment_batch b
                    JOIN active_configuration a ON a.singleton AND a.revision=b.configuration_revision
                        AND a.activation_version=b.configuration_activation_version
                    JOIN active_candidate_profile p ON p.singleton AND p.version=b.candidate_profile_version
                        AND p.activation_version=b.candidate_activation_version
                    WHERE b.id=l.current_assessment_batch_id AND b.offer_revision_id=l.current_revision_id
                        AND b.status='RECOMMENDATION' AND b.evaluation_source='AUTOMATED'
                        AND CASE ?::text
                          WHEN 'INSTANT' THEN b.route_instant AND l.recommendation_band='INSTANT'
                          WHEN 'PENDING' THEN b.route_pending AND l.recommendation_band='INSTANT'
                          WHEN 'DIGEST' THEN b.route_digest AND l.recommendation_band IN ('INSTANT', 'DIGEST')
                          ELSE FALSE END
                )
            )
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final DiscordDestination discord;
    @Autowired(required = false)
    private NotificationRecommendation recommendations;

    public JdbcOfferStore(JdbcTemplate jdbc, ObjectMapper json, DiscordDestination discord) {
        this.jdbc = jdbc;
        this.json = json;
        this.discord = discord;
    }

    @Override
    @Transactional
    public Observation observe(JobOfferRecord offer) {
        var metadata = offer.sourceMetadata();
        var employer = metadata == null ? null : metadata.employerPosting();
        String namespace = employer == null ? offer.sourcePlatform() : employer.identityNamespace();
        var identity = OfferIdentity.of(offer.sourceUrl(), namespace, offer.externalId());
        if (identity == null) return Observation.ignored(ObservationState.INVALID);
        lockIdentity();
        return observe(offer, identity, null, false);
    }

    @Override
    @Transactional
    public boolean markProviderUnavailable(String sourceUrl, String namespace) {
        var identity = OfferIdentity.of(sourceUrl, namespace, null);
        if (identity == null || identity.namespace() == null) return false;
        lockIdentity();
        var owners = canonicalOwners(identity);
        if (owners.size() != 1) return false;
        var owner = owners.getFirst();
        var current = current(owner);
        if (current == null || current.provenance() != JobOfferRecord.Provenance.PROVIDER
                || !identity.namespace().equals(current.namespace())) return false;
        var prior = findRevision(owner, current.revision()).orElseThrow();
        var metadata = prior.sourceMetadata();
        if (metadata == null || metadata.employerPosting() == null
                || Boolean.FALSE.equals(metadata.employerPosting().publiclyListed())) return false;
        var unavailable = prior.withSourceUrl(current.actionableUrl())
                .withSourceMetadata(metadata.withEmployerPosting(metadata.employerPosting().unlisted()));
        var activeIdentity = OfferIdentity.of(current.actionableUrl(), namespace, null);
        return activeIdentity != null && observe(unavailable, activeIdentity, null, false).state() == ObservationState.UPDATED;
    }

    // Shared by full offers, manual imports and email alerts until their transactions finish.
    void lockIdentity() {
        jdbc.query("SELECT pg_advisory_xact_lock(?)", ps -> ps.setLong(1, IDENTITY_LOCK), rs -> {});
    }

    enum IdentityMatch { ABSENT, EXISTING, CONFLICT }

    /** Call under the identity lock. Checks all canonical URL owners, including legacy aliases. */
    IdentityMatch inspectIdentity(OfferIdentity identity) {
        var owners = canonicalOwners(identity);
        if (owners.size() > 1) return IdentityMatch.CONFLICT;
        UUID urlOwner = owners.isEmpty() ? null : owners.getFirst();
        UUID providerOwner = providerOwner(identity);
        if (providerOwner != null && urlOwner != null && !providerOwner.equals(urlOwner)) {
            return IdentityMatch.CONFLICT;
        }
        UUID owner = providerOwner == null ? urlOwner : providerOwner;
        if (owner == null) return IdentityMatch.ABSENT;
        var revision = current(owner);
        return revision != null && revision.conflictsWith(identity) ? IdentityMatch.CONFLICT : IdentityMatch.EXISTING;
    }

    private List<UUID> canonicalOwners(OfferIdentity identity) {
        return jdbc.query("""
                SELECT DISTINCT offer_id FROM offer_url_alias WHERE canonical_url = ? LIMIT 2
                """, (rs, row) -> rs.getObject(1, UUID.class), identity.canonicalUrl());
    }

    private UUID providerOwner(OfferIdentity identity) {
        if (identity == null || identity.externalId() == null) return null;
        return jdbc.query("""
                SELECT offer_id FROM offer_provider_identity WHERE provider_namespace = ? AND external_id = ?
                """, (rs, row) -> rs.getObject(1, UUID.class), identity.namespace(), identity.externalId())
                .stream().findFirst().orElse(null);
    }

    Observation observeManual(JobOfferRecord offer, String textKey, UUID target, Long expectedRevision) {
        var identity = offer.sourceUrl() == null ? null : OfferIdentity.of(offer.sourceUrl(), null, null);
        if (offer.sourceUrl() != null && identity == null) return Observation.ignored(ObservationState.INVALID);
        return observe(offer, identity, new ManualObservation(textKey, target, expectedRevision), false);
    }

    /** Called under the identity lock, in the same transaction as the handoff receipt. */
    Observation observeVerifiedLead(JobOfferRecord offer, OfferIdentity identity) {
        return observe(offer, identity, null, true);
    }

    private Observation observe(JobOfferRecord offer, OfferIdentity identity, ManualObservation manual, boolean verifiedLead) {
        boolean isManual = manual != null;
        var opportunity = offer.opportunity();
        boolean marketplace = !isManual && opportunity != null && opportunity.origin() == Opportunity.Origin.MARKETPLACE_CLASSIFIED;
        boolean employer = !isManual && offer.sourceMetadata() != null && offer.sourceMetadata().employerPosting() != null;
        boolean direct = marketplace || employer;
        boolean restricted = marketplace && opportunity.restrictsNotification()
                || employer && Boolean.FALSE.equals(offer.sourceMetadata().employerPosting().publiclyListed());
        UUID exact = identity == null ? null : jdbc.query("SELECT offer_id FROM offer_url_alias WHERE source_url = ?",
                (rs, row) -> rs.getObject(1, UUID.class), offer.sourceUrl()).stream().findFirst().orElse(null);
        UUID providerMatch = providerOwner(identity);
        UUID urlMatch = exact;
        if (identity != null && (exact == null || isManual || direct || verifiedLead)) {
            var owners = canonicalOwners(identity);
            if (owners.size() > 1) return Observation.ignored(ObservationState.CONFLICT);
            if (urlMatch == null && !owners.isEmpty()) urlMatch = owners.getFirst();
            if (!owners.isEmpty() && !Objects.equals(urlMatch, owners.getFirst())) {
                return Observation.ignored(ObservationState.CONFLICT);
            }
        }
        if (providerMatch != null && urlMatch != null && !providerMatch.equals(urlMatch)) {
            return Observation.ignored(ObservationState.CONFLICT);
        }

        UUID offerId = providerMatch == null ? urlMatch : providerMatch;
        UUID textMatch = isManual && identity == null ? jdbc.query("""
                SELECT offer_id FROM manual_offer_text_identity WHERE content_hash = ?
                """, (rs, row) -> rs.getObject(1, UUID.class), manual.textKey()).stream().findFirst().orElse(null) : null;
        if (textMatch != null) offerId = textMatch;
        if (isManual && manual.target() != null) {
            if (offerId != null && !manual.target().equals(offerId)) return Observation.ignored(ObservationState.CONFLICT);
            offerId = manual.target();
        }
        Current current = offerId == null ? null : current(offerId);
        if (isManual && manual.target() != null && current == null) {
            return Observation.ignored(ObservationState.INVALID);
        }
        if (!isManual && current != null && current.conflictsWith(identity)) {
            return Observation.ignored(ObservationState.CONFLICT);
        }
        if (verifiedLead && current != null) {
            if (!Objects.equals(current.description(), offer.rawDescription())) {
                return Observation.ignored(ObservationState.CONFLICT);
            }
            registerIdentity(offer, identity, offerId, exact, providerMatch);
            return new Observation(ObservationState.UNCHANGED, offerId, current.revision());
        }

        boolean currentManual = current != null && current.provenance() == JobOfferRecord.Provenance.MANUAL;
        boolean keepManual = direct && currentManual;
        if (direct && current != null && (providerMatch != null || employer) && !currentManual) {
            if (offer.rawDescription() == null || offer.rawDescription().isBlank()) {
                offer = offer.withRawDescription(current.description());
            }
            if (offer.techStack() == null) offer = offer.withTechStack(current.technologies());
        }
        if (!isManual && !employer && currentManual && offer.sourceMetadata() != null && offer.sourceMetadata().listing() != null
                && (offer.rawDescription() == null || offer.rawDescription().isBlank())) {
            return new Observation(ObservationState.UNCHANGED, offerId, current.revision());
        }
        if (isManual && manual.target() != null) {
            if (!currentManual || !sameManualUrl(current.url(), offer.sourceUrl())) {
                return Observation.ignored(ObservationState.CONFLICT);
            }
        } else if (isManual && current != null && (!currentManual || textMatch != null)) {
            return new Observation(ObservationState.UNCHANGED, offerId, current.revision());
        }

        String stack = encode(offer.techStack());
        String salary = encode(offer.rawSalary());
        String metadata = encode(offer.sourceMetadata());
        OffsetDateTime published = offer.publishedAt() == null ? null
                : offer.publishedAt().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
        var hashes = jdbc.queryForObject("""
                SELECT base, CASE WHEN metadata IS NULL THEN base ELSE
                    encode(sha256(convert_to(jsonb_build_array(2, base, metadata)::text, 'UTF8')), 'hex') END
                FROM (SELECT workdone_revision_hash_v1(?, ?, ?, ?, ?::jsonb, ?, ?::jsonb, ?::timestamptz, ?, ?) AS base,
                    ?::jsonb AS metadata) input
                """, (rs, row) -> new ContentHashes(rs.getString(1), rs.getString(2)), offer.title(), offer.companyName(), offer.location(), offer.rawDescription(),
                stack, offer.salaryRange(), salary, published, offer.sourceDate(), offer.sourcePlatform(), metadata);

        if (isManual && current != null) {
            if (current.hash().equals(hashes.full())) {
                return new Observation(ObservationState.UNCHANGED, offerId, current.revision());
            }
            if (manual.expectedRevision() == null || manual.expectedRevision() != current.revision()) {
                return Observation.ignored(ObservationState.CONFLICT);
            }
        }
        boolean metadataOnly = !isManual && current != null && !currentManual && current.baseHash().equals(hashes.base());
        if (offerId == null) {
            offerId = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO job_offers (id, fingerprint, source_url, matching_score)
                    VALUES (?, ?, ?, NULL)
                    """, offerId, "offer:" + offerId, offer.sourceUrl());
        }
        if (identity != null) registerIdentity(offer, identity, offerId, exact, providerMatch);
        if (isManual && identity == null && textMatch == null) {
            jdbc.update("INSERT INTO manual_offer_text_identity (content_hash, offer_id) VALUES (?, ?)", manual.textKey(), offerId);
        }

        if (keepManual) {
            var known = latestProviderRevision(offerId, offer.sourcePlatform());
            if (known != null && known.hash().equals(hashes.full())) {
                return new Observation(ObservationState.UNCHANGED, offerId, known.revision());
            }
        }
        if (!isManual && current != null && !currentManual
                && (current.hash().equals(hashes.full()) || metadataOnly && current.claimed() && !restricted)) {
            jdbc.update("""
                    UPDATE offer_lifecycle SET actionable_url = ?, notifications_allowed = notifications_allowed AND ?
                    WHERE offer_id = ? AND (actionable_url IS DISTINCT FROM ? OR notifications_allowed AND ?)
                    """, offer.sourceUrl(), !restricted, offerId, offer.sourceUrl(), restricted);
            return new Observation(ObservationState.UNCHANGED, offerId, current.revision());
        }

        long revision = Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO offer_content_revision (offer_id, provenance, content_hash, title, company, location,
                    description, tech_stack, salary, raw_salary, published_at, source_date, source_platform, source_url,
                    similarity_fingerprint, ingestion_provider, source_metadata)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?::jsonb) RETURNING id
                """, Long.class, offerId, isManual ? "MANUAL" : "PROVIDER", hashes.full(),
                offer.title(), offer.companyName(), offer.location(), offer.rawDescription(),
                stack, offer.salaryRange(), salary, published, offer.sourceDate(), offer.sourcePlatform(), offer.sourceUrl(),
                offer.fingerprint(), offer.ingestionProvider(), metadata));
        if (current == null) {
            jdbc.update("""
                    INSERT INTO offer_lifecycle (offer_id, current_revision_id, actionable_url, processing_state,
                        recommendation_band, user_decision, notification_state, work_due_at, notifications_allowed, outbox_eligible)
                    VALUES (?, ?, ?, 'PENDING', 'UNCLASSIFIED', 'NONE', 'NOT_SENT', statement_timestamp(), ?, TRUE)
                    """, offerId, revision, offer.sourceUrl(), !isManual && !restricted);
            return new Observation(ObservationState.CREATED, offerId, revision);
        }
        if (keepManual) return new Observation(ObservationState.UPDATED, offerId, revision);
        if (metadataOnly && !current.claimed()) {
            jdbc.update("""
                    UPDATE offer_lifecycle SET current_revision_id = ?, actionable_url = ?,
                        notifications_allowed = notifications_allowed AND ? WHERE offer_id = ?
                    """, revision, offer.sourceUrl(), !restricted, offerId);
            return new Observation(ObservationState.UPDATED, offerId, revision);
        }
        jdbc.update("""
                UPDATE offer_lifecycle SET current_revision_id = ?, actionable_url = ?, processing_state = ?,
                    recommendation_band = ?, matching_score = NULL, priority_score = NULL, attempts = 0,
                    work_due_at = CASE WHEN ? THEN statement_timestamp() END, claim_token = NULL, notifications_allowed = FALSE
                WHERE offer_id = ?
                """, revision, offer.sourceUrl(), current.reprocessable() ? "PENDING" : "UNKNOWN",
                current.reprocessable() ? "UNCLASSIFIED" : "UNKNOWN", current.reprocessable(), offerId);
        return new Observation(ObservationState.UPDATED, offerId, revision);
    }

    private void registerIdentity(JobOfferRecord offer, OfferIdentity identity, UUID offerId, UUID exact, UUID providerMatch) {
        if (exact == null) jdbc.update("INSERT INTO offer_url_alias VALUES (?, ?, ?)",
                offer.sourceUrl(), identity.canonicalUrl(), offerId);
        if (identity.externalId() != null && providerMatch == null) {
            jdbc.update("INSERT INTO offer_provider_identity VALUES (?, ?, ?)", identity.namespace(), identity.externalId(), offerId);
        }
    }

    boolean exists(UUID offerId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM offer_lifecycle WHERE offer_id = ?)", Boolean.class, offerId));
    }

    private boolean sameManualUrl(String current, String requested) {
        return Objects.equals(OfferIdentity.manualCanonicalUrl(current), OfferIdentity.manualCanonicalUrl(requested));
    }

    private Current current(UUID offerId) {
        return jdbc.query("""
                SELECT l.current_revision_id, r.content_hash, r.source_platform,
                    COALESCE(p.provider_namespace, r.source_metadata->'employerPosting'->>'identityNamespace',
                        CASE WHEN r.provenance='MANUAL' THEN (
                            SELECT prior.source_metadata->'employerPosting'->>'identityNamespace'
                            FROM offer_content_revision prior WHERE prior.offer_id=l.offer_id
                              AND prior.source_metadata->'employerPosting'->>'identityNamespace' IS NOT NULL
                            ORDER BY prior.id DESC LIMIT 1
                        ) END), p.external_id,
                    l.processing_state <> 'UNKNOWN' OR coalesce(l.legacy_status IN ('APPLIED', 'REJECTED'), FALSE),
                    workdone_revision_hash_v1(r.title, r.company, r.location, r.description, r.tech_stack,
                        r.salary, r.raw_salary, r.published_at, r.source_date, r.source_platform),
                    l.claim_token IS NOT NULL, r.provenance, r.source_url, r.description, r.tech_stack, l.actionable_url
                FROM offer_lifecycle l JOIN offer_content_revision r ON r.id = l.current_revision_id
                LEFT JOIN offer_provider_identity p ON p.offer_id = l.offer_id WHERE l.offer_id = ? FOR UPDATE OF l
                """, (rs, row) -> new Current(rs.getLong(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getBoolean(6), rs.getString(7), rs.getBoolean(8),
                JobOfferRecord.Provenance.valueOf(rs.getString(9)), rs.getString(10), rs.getString(11),
                decode(rs.getString(12), new TypeReference<List<String>>() {}), rs.getString(13)), offerId).stream().findFirst().orElse(null);
    }

    private ProviderRevision latestProviderRevision(UUID offerId, String platform) {
        return jdbc.query("""
                SELECT id, content_hash FROM offer_content_revision
                WHERE offer_id=? AND provenance='PROVIDER' AND source_platform=? ORDER BY id DESC LIMIT 1
                """, (rs, row) -> new ProviderRevision(rs.getLong(1), rs.getString(2)),
                offerId, platform).stream().findFirst().orElse(null);
    }

    @Override
    public Optional<JobOfferRecord> findRevision(UUID offerId, long revisionId) {
        return jdbc.query("""
                SELECT r.*, r.source_url AS actionable_url, NULL::float8 AS matching_score,
                    NULL::float8 AS priority_score, NULL::text AS external_id
                FROM offer_content_revision r WHERE r.offer_id = ? AND r.id = ?
                """, (rs, row) -> readOffer(rs), offerId, revisionId).stream().findFirst();
    }

    @Override
    @Transactional
    public List<Claim> claimPending() {
        jdbc.update("""
                WITH expired AS (
                    SELECT offer_id FROM offer_lifecycle WHERE processing_state = 'CLAIMED' AND attempts = 3
                      AND work_due_at <= statement_timestamp() ORDER BY work_due_at, offer_id LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE offer_lifecycle l SET processing_state = 'FAILED', claim_token = NULL, work_due_at = NULL,
                    notifications_allowed = FALSE
                FROM expired WHERE l.offer_id = expired.offer_id
                """, BATCH_SIZE);
        return jdbc.query("""
                WITH due AS (
                    SELECT offer_id, work_due_at FROM offer_lifecycle
                    WHERE work_due_at <= statement_timestamp() AND attempts < 3
                    ORDER BY work_due_at, offer_id LIMIT ? FOR UPDATE SKIP LOCKED
                ), claimed AS (
                    UPDATE offer_lifecycle l SET processing_state = 'CLAIMED', claim_token = gen_random_uuid(),
                        attempts = l.attempts + 1, work_due_at = statement_timestamp() + INTERVAL '10 minutes',
                        notifications_allowed = l.notifications_allowed AND l.attempts = 0
                    FROM due WHERE l.offer_id = due.offer_id RETURNING l.*, due.work_due_at AS original_due
                )
                SELECT r.*, l.actionable_url, l.matching_score, l.priority_score, l.claim_token, l.attempts, l.work_due_at,
                    p.external_id FROM claimed l JOIN offer_content_revision r ON r.id = l.current_revision_id
                    LEFT JOIN offer_provider_identity p ON p.offer_id = l.offer_id
                ORDER BY l.original_due, l.offer_id
                """, (rs, row) -> new Claim(rs.getObject("offer_id", UUID.class), rs.getLong("id"),
                    rs.getObject("claim_token", UUID.class), rs.getInt("attempts"), readOffer(rs),
                    rs.getObject("work_due_at", java.time.OffsetDateTime.class).toInstant()), BATCH_SIZE);
    }

    @Override
    @Transactional
    public Completion finish(Claim claim, ProcessingResult result) {
        return queueInstant(claim, result, finish(claim, result, !result.filtered()));
    }

    private Completion queueInstant(Claim claim, ProcessingResult result, Completion completion) {
        if (completion == Completion.NOTIFICATION_ELIGIBLE && result.band() == MatchingBand.INSTANT) {
            reserveNotification(claim.offerId(), claim.revisionId(), NotificationRoute.INSTANT);
        }
        return completion;
    }

    @Override
    @Transactional
    public Completion finishStructured(Claim claim, AssessmentBatch assessment) {
        var primary = assessment.primary();
        boolean filtered = assessment.status() != AssessmentBatch.Status.RECOMMENDATION;
        var result = filtered ? ProcessingResult.rejected() : new ProcessingResult(primary.matchingScore(),
                primary.priorityScore(), primary.band(), false);
        var completion = finish(claim, result, !filtered && primary.restrictions().any());
        if (!completion.stored()) return completion;
        long id = AssessmentHistory.append(jdbc, json, claim.offerId(), claim.revisionId(), assessment, true);
        jdbc.update("UPDATE offer_lifecycle SET current_assessment_batch_id=? WHERE offer_id=?", id, claim.offerId());
        return queueInstant(claim, result, completion);
    }

    private Completion finish(Claim claim, ProcessingResult result, boolean routeAllowed) {
        return jdbc.query("""
                UPDATE offer_lifecycle SET processing_state = ?, recommendation_band = ?, matching_score = ?,
                    priority_score = ?, work_due_at = NULL, claim_token = NULL, current_assessment_batch_id = NULL,
                    notifications_allowed = (notifications_allowed AND outbox_eligible AND ? AND user_decision = 'NONE' AND NOT ghost_job
                        AND attempts = 1 AND legacy_status IS NULL AND notification_state = 'NOT_SENT'
                        AND notification_attempted_at IS NULL)
                WHERE offer_id = ? AND current_revision_id = ? AND claim_token = ? AND work_due_at > statement_timestamp()
                RETURNING notifications_allowed
                """, (rs, row) -> rs.getBoolean(1) ? Completion.NOTIFICATION_ELIGIBLE : Completion.STORED,
                result.filtered() ? "FILTERED" : "PROCESSED", result.band() == null ? "UNCLASSIFIED" : result.band().name(),
                result.match(), result.priority(), routeAllowed, claim.offerId(), claim.revisionId(), claim.token())
                .stream().findFirst().orElse(Completion.STALE);
    }

    @Override
    public boolean fail(Claim claim) {
        return jdbc.update("""
                UPDATE offer_lifecycle SET processing_state = 'FAILED', claim_token = NULL, notifications_allowed = FALSE,
                    work_due_at = CASE attempts WHEN 1 THEN statement_timestamp() + INTERVAL '1 minute'
                        WHEN 2 THEN statement_timestamp() + INTERVAL '5 minutes' END
                WHERE offer_id = ? AND current_revision_id = ? AND claim_token = ?
                """, claim.offerId(), claim.revisionId(), claim.token()) == 1;
    }

    @Override
    public boolean requeue(UUID offerId, long revisionId) {
        return jdbc.update("""
                UPDATE offer_lifecycle SET processing_state = 'PENDING', recommendation_band = 'UNCLASSIFIED',
                    attempts = 0, work_due_at = statement_timestamp(), notifications_allowed = FALSE,
                    matching_score = NULL, priority_score = NULL
                WHERE offer_id = ? AND current_revision_id = ? AND processing_state IN ('UNKNOWN', 'FAILED', 'FILTERED', 'PROCESSED')
                """, offerId, revisionId) == 1;
    }

    @Override
    public boolean decide(String sourceUrl, Decision decision) {
        return jdbc.update("""
                UPDATE offer_lifecycle l SET user_decision = ?, notifications_allowed = FALSE FROM offer_url_alias a
                WHERE a.source_url = ? AND a.offer_id = l.offer_id
                """, decision.name(), sourceUrl) == 1;
    }

    @Override
    public boolean decideById(UUID offerId, Decision decision) {
        return jdbc.update("""
                UPDATE offer_lifecycle SET user_decision = ?, notifications_allowed = FALSE WHERE offer_id = ?
                """, decision.name(), offerId) == 1;
    }

    public enum DiscordDecisionResult { SAVED, ALREADY_SAVED, ALREADY_DECIDED, STALE, MISSING, FORBIDDEN }

    private record DecisionTarget(UUID offerId, long revision, String decision) {}

    @Transactional
    public DiscordDecisionResult decideFromDiscord(UUID offerId, String alias, Long revision, Decision decision,
                                                    String messageId, String profileChannel) {
        var row = jdbc.query("""
                SELECT l.offer_id, l.current_revision_id, l.user_decision
                FROM offer_lifecycle l WHERE l.offer_id=COALESCE(?,
                    (SELECT a.offer_id FROM offer_url_alias a WHERE a.source_url=?))
                FOR UPDATE OF l
                """, (rs, index) -> new DecisionTarget(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3)),
                offerId, alias).stream().findFirst().orElse(null);
        if (row == null) return profileChannel == null ? DiscordDecisionResult.MISSING : DiscordDecisionResult.FORBIDDEN;
        Long delivered = messageId == null ? null : jdbc.query("""
                SELECT i.revision_id FROM notification_item i JOIN notification_outbox n ON n.id=i.notification_id
                WHERE i.offer_id=? AND NOT i.cancelled AND n.state='SENT' AND n.message_id=?
                    AND (? = '' OR n.discord_channel_id=?)
                """, (rs, index) -> rs.getLong(1), row.offerId(), messageId,
                profileChannel == null ? "" : profileChannel, profileChannel).stream().findFirst().orElse(null);
        if (profileChannel != null && delivered == null) return DiscordDecisionResult.FORBIDDEN;
        if (revision == null) {
            // Buttons sent before revision IDs existed can only act on a provable revision.
            revision = delivered != null ? delivered : jdbc.queryForObject("""
                    SELECT CASE WHEN count(*)=1 THEN min(id) END FROM offer_content_revision WHERE offer_id=?
                    """, Long.class, row.offerId());
        }
        if (revision == null || revision != row.revision() || delivered != null && !delivered.equals(revision)) {
            return DiscordDecisionResult.STALE;
        }
        if (decision.name().equals(row.decision())) return DiscordDecisionResult.ALREADY_SAVED;
        if (!"NONE".equals(row.decision()) && !"UNKNOWN".equals(row.decision())) {
            return DiscordDecisionResult.ALREADY_DECIDED;
        }
        decideById(row.offerId(), decision);
        jdbc.update("""
                INSERT INTO discord_offer_decision(offer_id,revision_id,assessment_id,decision)
                SELECT l.offer_id,l.current_revision_id,b.id,l.user_decision
                FROM offer_lifecycle l LEFT JOIN offer_assessment_batch b
                    ON b.id=l.current_assessment_batch_id AND b.offer_revision_id=l.current_revision_id
                WHERE l.offer_id=?
                """, row.offerId());
        return DiscordDecisionResult.SAVED;
    }

    public record ManualDecisionCandidate(UUID offerId, long revision, String title) {}

    public List<ManualDecisionCandidate> manualForDecision(UUID after, int limit) {
        return jdbc.query("""
                SELECT l.offer_id,l.current_revision_id,
                    coalesce(r.title, nullif(split_part(left(r.description, 80), E'\\n', 1), ''))
                FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id
                WHERE r.provenance='MANUAL' AND l.user_decision='NONE' AND l.offer_id>?
                ORDER BY l.offer_id LIMIT ?
                """, (rs, index) -> new ManualDecisionCandidate(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3)),
                after == null ? new UUID(0, 0) : after, limit);
    }

    private static final String NOTIFICATION_PROFILE = """
            LEFT JOIN offer_assessment_batch batch ON batch.id=l.current_assessment_batch_id
            LEFT JOIN search_profile sp ON sp.id=batch.primary_profile_id
            LEFT JOIN configuration_search_profile ref ON ref.configuration_revision=batch.configuration_revision
                AND ref.search_profile_id=sp.id
            LEFT JOIN search_profile_revision pr ON pr.search_profile_id=sp.id AND pr.revision=ref.search_profile_revision
            """;
    private static final String CANDIDATE = """
            SELECT r.*, l.actionable_url, l.matching_score, l.priority_score, p.external_id, sp.profile_key,
                (SELECT to_jsonb(ni)->'recommendation' FROM notification_item ni WHERE ni.offer_id=l.offer_id) AS snapshot,
                (SELECT a.evidence FROM offer_assessment a
                    WHERE a.batch_id=batch.id AND a.search_profile_id=sp.id) AS evidence,
                batch.summary->'requirements' AS requirements,
                (SELECT a.evidence->>'eligibility' FROM offer_assessment a
                    WHERE a.batch_id=batch.id AND a.search_profile_id=sp.id) AS eligibility
            FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id
            LEFT JOIN offer_provider_identity p ON p.offer_id=l.offer_id
            """ + NOTIFICATION_PROFILE;
    private static final String ELIGIBLE = """
            WHERE l.notifications_allowed AND l.processing_state='PROCESSED' AND l.user_decision='NONE'
                AND NOT l.ghost_job AND l.legacy_status IS NULL AND l.attempts=1
            """ + ROUTING_ALLOWED;
    private static final String UNRESERVED = ELIGIBLE + """
            AND l.outbox_eligible AND l.notification_state='NOT_SENT' AND l.notification_attempted_at IS NULL
            AND NOT EXISTS (SELECT FROM notification_item i WHERE i.offer_id=l.offer_id)
            """;
    private static final String INHERITS = "pr.settings->>'notifications' IS NULL";
    private static final String OVERRIDE_MODE = """
            pr.settings#>>'{notifications,enabled}'='true' AND pr.settings#>>'{notifications,mode}'=?
            """;
    private static final String PRIORITY_LIMIT = " ORDER BY l.priority_score DESC NULLS LAST, l.offer_id LIMIT ?";

    @Override
    public List<NotificationCandidate> notificationCandidates(MatchingBand band) {
        if (band == MatchingBand.DIGEST) {
            return jdbc.query(CANDIDATE + UNRESERVED + " AND " + INHERITS + "\n" + """
                    AND (batch.id IS NOT NULL OR l.recommendation_band='DIGEST')
                    """ + PRIORITY_LIMIT, this::candidate, DIGEST.name(), DIGEST.name(), MAX_OFFERS);
        }
        return jdbc.query(CANDIDATE + """
                LEFT JOIN notification_instant_quota q ON q.search_profile_id=sp.id
                    AND q.local_date=(statement_timestamp() AT TIME ZONE 'Europe/Warsaw')::date
                """ + UNRESERVED + " AND ((? AND " + INHERITS + ") OR (" + OVERRIDE_MODE + """
                    AND coalesce(q.reserved,0)<(pr.settings#>>'{notifications,maxOffers}')::integer))
                """ + PRIORITY_LIMIT, this::candidate, PENDING.name(), PENDING.name(), discord.globalEnabled(PENDING),
                INSTANT.name(), MAX_OFFERS);
    }

    @Override
    public List<NotificationCandidate> profileDigestCandidates(DigestCycle cycle, int limit) {
        return jdbc.query(CANDIDATE + UNRESERVED + " AND " + OVERRIDE_MODE + """
                AND sp.id=? AND batch.configuration_activation_version=? AND batch.evaluated_at<=?
                AND NOT EXISTS (SELECT FROM notification_digest_cycle c WHERE c.search_profile_id=sp.id AND c.cycle_date=?)
                """ + PRIORITY_LIMIT, this::candidate, DIGEST.name(), DIGEST.name(), DIGEST.name(), cycle.profileId(),
                cycle.activationVersion(), cycle.dueAt().atOffset(ZoneOffset.UTC), cycle.date(), limit);
    }

    private NotificationCandidate candidate(ResultSet rs, int row) throws SQLException {
        var eligibility = rs.getString("eligibility");
        var profile = rs.getString("profile_key");
        return new NotificationCandidate(rs.getLong("id"), readOffer(rs),
                eligibility == null ? null : Eligibility.Outcome.valueOf(eligibility),
                profile == null ? null : SearchProfile.Key.valueOf(profile),
                OfferContentBuilder.cv(decode(rs.getString("snapshot"), new TypeReference<>() {})),
                OfferContentBuilder.evidence(decode(rs.getString("evidence"), new TypeReference<>() {}),
                        decode(rs.getString("requirements"), new TypeReference<>() {})));
    }

    @Override
    @Transactional
    public boolean reserveNotification(UUID offerId, long revisionId) {
        return reserveNotification(offerId, revisionId, INSTANT);
    }

    @Override
    @Transactional
    public boolean reserveNotification(UUID offerId, long revisionId, NotificationRoute route) {
        if (route == DIGEST) throw new IllegalArgumentException("Use a digest reservation");
        var plan = lockNotificationPlan(offerId, revisionId, route);
        if (plan == null) return false;
        if (plan.channelId() == null) {
            if (!discord.globalEnabled(route)) return false;
        } else if (route == LEGACY_FALLBACK || !INSTANT.name().equals(plan.mode()) || !reserveDailyQuota(plan)) {
            return false;
        }
        append(null, offerId, route, 0, plan, null);
        return true;
    }

    private boolean reserveDailyQuota(NotificationPlan plan) {
        return jdbc.update("""
                INSERT INTO notification_instant_quota(search_profile_id,local_date,reserved)
                VALUES (?, (statement_timestamp() AT TIME ZONE 'Europe/Warsaw')::date, 1)
                ON CONFLICT (search_profile_id,local_date)
                DO UPDATE SET reserved=notification_instant_quota.reserved+1 WHERE notification_instant_quota.reserved<?
                """, plan.profileId(), plan.limit()) == 1;
    }

    @Override
    @Transactional
    public void enqueueDigest(List<List<NotificationCandidate>> parts) {
        appendDigest(parts, null);
    }

    @Override
    @Transactional
    public boolean enqueueProfileDigest(DigestCycle cycle, List<List<NotificationCandidate>> parts) {
        // Keep activation stable until the cycle marker and all of its items commit together.
        var revision = jdbc.queryForList("""
                SELECT revision FROM active_configuration WHERE singleton AND activation_version=? FOR SHARE
                """, Integer.class, cycle.activationVersion());
        if (revision.isEmpty()) return false;
        int marked = jdbc.update("""
                INSERT INTO notification_digest_cycle(search_profile_id,cycle_date,due_at,
                    configuration_revision,configuration_activation_version)
                VALUES (?,?,?,?,?) ON CONFLICT (search_profile_id,cycle_date) DO NOTHING
                """, cycle.profileId(), cycle.date(), cycle.dueAt().atOffset(ZoneOffset.UTC), revision.getFirst(),
                cycle.activationVersion());
        if (marked == 0) return false;
        appendDigest(parts, cycle);
        return true;
    }

    private void appendDigest(List<List<NotificationCandidate>> parts, DigestCycle cycle) {
        int count = parts.stream().mapToInt(List::size).sum();
        if (count > MAX_OFFERS) throw new IllegalArgumentException("Too many digest items");
        for (var part : parts) {
            Long id = null;
            NotificationPlan first = null;
            int position = 0;
            for (var entry : part) {
                var offerId = UUID.fromString(entry.offer().id());
                var plan = lockNotificationPlan(offerId, entry.revisionId(), DIGEST);
                if (plan == null || !Objects.equals(plan.profile(), entry.profile())) continue;
                if (cycle == null ? plan.channelId() != null : !DIGEST.name().equals(plan.mode())
                        || !cycle.profileId().equals(plan.profileId()) || cycle.activationVersion() != plan.activation()) continue;
                if (cycle != null && count > plan.limit()) throw new IllegalArgumentException("Profile digest limit exceeded");
                if (first == null) first = plan;
                if (!first.equals(plan)) continue;
                id = append(id, offerId, DIGEST, position++, plan, cycle);
            }
        }
    }

    private record NotificationPlan(Integer revision, Long activation, UUID profileId, Integer profileRevision,
                                    SearchProfile.Key profile, String mode, String channelId, Integer limit) {}

    private NotificationPlan lockNotificationPlan(UUID offer, long revision, NotificationRoute route) {
        return jdbc.query("""
                SELECT cfg.revision, cfg.activation_version, sp.id AS profile_id, ref.search_profile_revision, sp.profile_key,
                    pr.settings#>>'{notifications,mode}' AS mode, pr.settings#>>'{notifications,channelId}' AS channel,
                    (pr.settings#>>'{notifications,maxOffers}')::integer AS max_offers
                FROM offer_lifecycle l JOIN active_configuration cfg ON cfg.singleton
                """ + NOTIFICATION_PROFILE + UNRESERVED + """
                AND l.offer_id=? AND l.current_revision_id=?
                AND (batch.id IS NULL OR ref.search_profile_revision IS NOT NULL)
                AND (pr.settings->>'notifications' IS NULL OR pr.settings#>>'{notifications,enabled}'='true')
                FOR UPDATE OF l
                """, (rs, row) -> new NotificationPlan(rs.getObject("revision", Integer.class),
                rs.getObject("activation_version", Long.class), rs.getObject("profile_id", UUID.class),
                rs.getObject("search_profile_revision", Integer.class),
                rs.getString("profile_key") == null ? null : SearchProfile.Key.valueOf(rs.getString("profile_key")),
                rs.getString("mode"), rs.getString("channel"), rs.getObject("max_offers", Integer.class)),
                route.name(), route.name(), offer, revision).stream().findFirst().orElse(null);
    }

    private String snapshot(UUID offer) {
        var ids = jdbc.queryForMap("""
                SELECT l.current_revision_id, l.current_assessment_batch_id, b.candidate_profile_version,
                    statement_timestamp() AS selected_at
                FROM offer_lifecycle l JOIN offer_assessment_batch b ON b.id=l.current_assessment_batch_id
                WHERE l.offer_id=?
                """, offer);
        long revision = (Long) ids.get("current_revision_id");
        String fallback = encode(Map.of("status", "UNAVAILABLE", "label", "dobór niedostępny",
                "candidateVersion", ids.get("candidate_profile_version"), "selectedAt", ids.get("selected_at").toString()));
        if (recommendations == null) return fallback;
        // Dobór używa wyłącznie JDBC. Nie wymaga obsługi zagnieżdżonych transakcji przez JPA.
        return jdbc.execute((ConnectionCallback<String>) connection -> {
            var savepoint = connection.setSavepoint();
            try {
                return encode(recommendations.select(findRevision(offer, revision).orElseThrow(), revision,
                        (Long) ids.get("current_assessment_batch_id")));
            } catch (RuntimeException unavailable) {
                connection.rollback(savepoint);
                return fallback;
            } finally {
                connection.releaseSavepoint(savepoint);
            }
        });
    }

    // The lifecycle lock serializes reservation across all routes. A failed insert rolls back the quota and permission.
    private Long append(Long id, UUID offer, NotificationRoute route, int position, NotificationPlan plan, DigestCycle cycle) {
        String snapshot = plan.profile() == null ? null : snapshot(offer);
        jdbc.update("UPDATE offer_lifecycle SET outbox_eligible=false WHERE offer_id=?", offer);
        if (id == null) {
            var target = discord.snapshot(route, plan.channelId());
            id = jdbc.queryForObject("""
                    INSERT INTO notification_outbox(route,configuration_revision,configuration_activation_version,
                        search_profile_id,search_profile_revision,delivery_target,discord_channel_id,destination_sha256,cycle_date)
                    VALUES (?,?,?,?,?,?,?,?,?) RETURNING id
                    """, Long.class, route.name(), plan.revision(), plan.activation(), plan.profileId(), plan.profileRevision(),
                    target.kind().name(), target.channelId(), target.binding(), cycle == null ? null : cycle.date());
        }
        jdbc.update("""
                INSERT INTO notification_item(offer_id,revision_id,assessment_id,candidate_activation,url_hash,notification_id,position,recommendation)
                SELECT offer_id,current_revision_id,current_assessment_batch_id,
                    (SELECT activation_version FROM active_candidate_profile WHERE singleton),md5(actionable_url),?,?,?::jsonb
                FROM offer_lifecycle WHERE offer_id=?
                """, id, position, snapshot, offer);
        return id;
    }

    @Override
    public List<NotificationCandidate> lockForDelivery(long notificationId, NotificationRoute route) {
        return jdbc.query(CANDIDATE + """
                JOIN notification_item i ON i.offer_id=l.offer_id AND i.revision_id=l.current_revision_id
                    AND i.assessment_id IS NOT DISTINCT FROM l.current_assessment_batch_id
                    AND i.url_hash=md5(l.actionable_url)
                """ + ELIGIBLE + """
                AND i.notification_id=? AND NOT i.cancelled AND l.notification_state IN ('NOT_SENT','UNKNOWN')
                AND r.provenance='PROVIDER'
                AND i.candidate_activation=(SELECT activation_version FROM active_candidate_profile WHERE singleton)
                ORDER BY i.position FOR UPDATE OF l
                """, this::candidate, route.name(), route.name(), notificationId);
    }

    private JobOfferRecord readOffer(ResultSet rs) throws SQLException {
        var date = rs.getObject("published_at", OffsetDateTime.class);
        return JobOfferRecord.builder().id(rs.getString("offer_id")).externalId(rs.getString("external_id"))
                .fingerprint(rs.getString("similarity_fingerprint")).sourceUrl(rs.getString("actionable_url"))
                .title(rs.getString("title")).companyName(rs.getString("company")).location(rs.getString("location"))
                .rawDescription(rs.getString("description")).salaryRange(rs.getString("salary"))
                .rawSalary(decode(rs.getString("raw_salary"), new TypeReference<Map<String, String>>() {}))
                .sourceMetadata(decode(rs.getString("source_metadata"), new TypeReference<SourceMetadata>() {}))
                .techStack(decode(rs.getString("tech_stack"), new TypeReference<List<String>>() {}))
                .sourcePlatform(rs.getString("source_platform")).ingestionProvider(rs.getString("ingestion_provider"))
                .sourceDate(rs.getString("source_date"))
                .provenance(JobOfferRecord.Provenance.valueOf(rs.getString("provenance")))
                .publishedAt(date == null ? null : date.toInstant()).matchingScore(rs.getObject("matching_score", Double.class))
                .priorityScore(rs.getObject("priority_score", Double.class)).build();
    }

    private String encode(Object value) {
        if (value == null) return null;
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid offer revision JSON", e);
        }
    }

    private <T> T decode(String value, TypeReference<T> type) {
        if (value == null) return null;
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException e) {
            // Legacy JSONB remains available in the imported revision.
            return null;
        }
    }

    private record ContentHashes(String base, String full) {}
    private record ProviderRevision(long revision, String hash) {}

    private record ManualObservation(String textKey, UUID target, Long expectedRevision) {}

    private record Current(long revision, String hash, String source, String namespace, String externalId, boolean reprocessable,
                           String baseHash, boolean claimed, JobOfferRecord.Provenance provenance, String url,
                           String description, List<String> technologies, String actionableUrl) {
        boolean conflictsWith(OfferIdentity incoming) {
            if (provenance == JobOfferRecord.Provenance.MANUAL && namespace == null) return false;
            String owner = namespace == null ? OfferIdentity.namespace(source) : namespace;
            return (owner != null && incoming.namespace() != null && !owner.equals(incoming.namespace()))
                    || (externalId != null && incoming.externalId() != null && !externalId.equals(incoming.externalId()));
        }
    }
}
