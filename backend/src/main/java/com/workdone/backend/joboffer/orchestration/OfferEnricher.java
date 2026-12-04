package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.joboffer.analysis.OfferFingerprintFactory;
import com.workdone.backend.common.model.JobOfferRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;


@Component
@RequiredArgsConstructor
public class OfferEnricher {

    private final OfferFingerprintFactory fingerprintFactory;

    public JobOfferRecord withSimilarityHint(JobOfferRecord offer) {
        return offer.withFingerprint(fingerprintFactory.createFrom(offer.title(), offer.companyName(), offer.location()));
    }

    public JobOfferRecord cleanAndEnrich(JobOfferRecord offer) {
        if (offer.provenance() == JobOfferRecord.Provenance.MANUAL) return offer;
        String title = offer.title() == null ? "Bez tytułu" : offer.title().replaceAll("\\s+", " ").trim();
        String company = offer.companyName() == null ? "Nieznana" : offer.companyName().trim();
        return offer.toBuilder().title(title).companyName(company).build();
    }
}
