package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

public interface JobProvider {

    enum Scope { GLOBAL, CONTEXTUAL }

    String sourceName();

    List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics);

    default List<JobOfferRecord> fetchOffers(SearchContext context) {
        return fetchOffers(context, new ProviderRunMetrics());
    }

    default String sourceOf(JobOfferRecord offer) {
        return null;
    }

    default Scope scope() {
        return Scope.CONTEXTUAL;
    }

    default String requestKey(SearchContext context) {
        String location = (context.location() == null || context.isGlobalRemote())
                ? SearchContext.REMOTE_GLOBAL
                : context.location().trim().toLowerCase(Locale.ROOT);
        String keywords = context.keywords() == null ? "" : String.join(",", context.keywords());
        return sourceName() + "|" + context.remoteOnly() + "|" + location + "|" + keywords;
    }

    static <T> List<JobOfferRecord> collectOffers(List<T> items, Function<T, JobOfferRecord> mapper,
            Predicate<JobOfferRecord> keywords, Predicate<JobOfferRecord> location, Row row) {
        row.add(RECEIVED_OFFERS, items.size());
        var offers = new ArrayList<JobOfferRecord>();
        for (T item : items) {
            JobOfferRecord offer;
            try {
                offer = item == null ? null : mapper.apply(item);
            } catch (IllegalArgumentException e) {
                offer = null;
            }
            if (offer == null || offer.sourceUrl() == null || offer.sourceUrl().isBlank()) row.increment(INVALID_OFFERS);
            else if (!keywords.test(offer)) row.increment(KEYWORD_FILTERED);
            else if (!location.test(offer)) row.increment(LOCATION_FILTERED);
            else offers.add(offer);
        }
        row.add(RETURNED_OFFERS, offers.size());
        return offers;
    }
}
