package com.workdone.backend.joboffer.storage;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.manual.ManualOfferException;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import com.workdone.backend.joboffer.manual.ManualOfferRequest;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static com.workdone.backend.joboffer.manual.ManualOfferException.conflict;
import static com.workdone.backend.joboffer.manual.ManualOfferException.invalid;

@Service
@Profile("!test")
@RequiredArgsConstructor
public class NfjLeadHandoff {
    private static final String NAMESPACE = "nofluffjobs";

    private final JdbcOfferStore offers;
    private final JdbcTemplate jdbc;
    private final ManualOfferJson json;
    private final TechStackExtractor extractor;
    private final OfferEnricher enricher;

    public enum Outcome { CREATED, EXISTING }

    public record Result(UUID offerId, long offerRevision, String canonicalUrl, Outcome observation, boolean replayed) {}

    private record Lead(OfferIdentity identity, String title, String company, String location) {}

    @Transactional
    public Result submit(String externalId, ManualOfferRequest request) {
        if (externalId == null || !externalId.matches("[A-Za-z0-9][A-Za-z0-9-]{0,254}")) throw invalid("EXTERNAL_ID");
        if (request.sourceUrl() != null || request.sourcePlatform() != null) throw invalid("SOURCE_OVERRIDE");
        if (!request.hasFullDescription()) throw invalid("DESCRIPTION");
        String key = json.key(request);

        offers.lockIdentity();
        var lead = jdbc.query("""
                SELECT provider_namespace, external_id, canonical_url, title, company, location FROM email_alert_lead
                WHERE provider_namespace=? AND external_id=?
                """, (rs, row) -> new Lead(new OfferIdentity(rs.getString(3), rs.getString(1), rs.getString(2)),
                rs.getString(4), rs.getString(5), rs.getString(6)), NAMESPACE, externalId)
                .stream().findFirst().orElseThrow(() -> new ManualOfferException(HttpStatus.NOT_FOUND, "LEAD_NOT_FOUND"));
        var identity = lead.identity();
        var prior = jdbc.query("""
                SELECT offer_id, offer_revision, observation, request_sha256 FROM nfj_lead_handoff
                WHERE provider_namespace=? AND external_id=?
                """, (rs, row) -> {
            if (!key.equals(rs.getString("request_sha256"))) throw conflict("LEAD_HANDOFF_CONTENT_CONFLICT");
            return new Result(rs.getObject("offer_id", UUID.class), rs.getLong("offer_revision"), identity.canonicalUrl(),
                    Outcome.valueOf(rs.getString("observation")), true);
        }, identity.namespace(), identity.externalId()).stream().findFirst();
        if (prior.isPresent()) return prior.get();

        var offer = request.toOffer(extractor).toBuilder()
                .sourceUrl(identity.canonicalUrl()).sourcePlatform(identity.namespace()).externalId(identity.externalId())
                .title(request.title() == null ? lead.title() : request.title())
                .companyName(request.company() == null ? lead.company() : request.company())
                .location(request.employerLocation() == null ? lead.location() : request.employerLocation())
                .provenance(JobOfferRecord.Provenance.PROVIDER).build();
        var observation = offers.observeVerifiedLead(enricher.withSimilarityHint(offer), identity);
        var outcome = switch (observation.state()) {
            case CREATED -> Outcome.CREATED;
            case UNCHANGED -> Outcome.EXISTING;
            case CONFLICT -> throw conflict("OFFER_IDENTITY_OR_CONTENT_CONFLICT");
            default -> throw new IllegalStateException("Nieoczekiwany wynik zapisu oferty NFJ.");
        };
        jdbc.update("""
                INSERT INTO nfj_lead_handoff (provider_namespace, external_id, request_sha256, offer_id, offer_revision, observation)
                VALUES (?, ?, ?, ?, ?, ?)
                """, identity.namespace(), identity.externalId(), key, observation.offerId(), observation.revisionId(), outcome.name());
        return new Result(observation.offerId(), observation.revisionId(), identity.canonicalUrl(), outcome, false);
    }
}
