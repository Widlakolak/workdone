package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;


import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

public interface JobProvider {

    enum Scope { GLOBAL, CONTEXTUAL }

    String sourceName();

    List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics);

    default List<JobOfferRecord> fetchOffers(SearchContext context) {
        return fetchOffers(context, new ProviderRunMetrics());
    }

    /** Dostawca wyznacza zapytania na podstawie wspólnej grupy kryteriów. */
    default boolean plansOwnQueries() { return false; }

    default List<JobOfferRecord> fetchPlanned(SearchPlanner.Request request, ProviderRunMetrics metrics) {
        if (!request.rotates()) return fetchOffers(request.query(), metrics);
        var row = metrics.row(sourceName(), null);
        long before = row.count(REQUESTS);
        try {
            return fetchOffers(request.query(), metrics);
        } finally {
            if (row.count(REQUESTS) > before) request.attempted(request.criteria(), "", row);
        }
    }

    interface AvailabilityReporting extends JobProvider {
        Discovery discover(SearchPlanner.Request request, ProviderRunMetrics metrics);
    }

    record Discovery(List<JobOfferRecord> offers, List<UnavailableListing> unavailable) {
        public Discovery {
            offers = List.copyOf(offers);
            unavailable = List.copyOf(unavailable);
        }
    }

    record UnavailableListing(String sourceUrl, String namespace, String source) {}

    default String sourceOf(JobOfferRecord offer) {
        return null;
    }

    default Scope scope() {
        return Scope.CONTEXTUAL;
    }

    default String requestKey(SearchContext context) {
        if (scope() == Scope.GLOBAL) return sourceName();
        String location = (context.location() == null || context.isGlobalRemote())
                ? SearchContext.REMOTE_GLOBAL
                : context.location().trim().toLowerCase(Locale.ROOT);
        String keywords = context.keywords() == null ? "" : String.join(",", context.keywords());
        return sourceName() + "|" + context.remoteOnly() + "|" + location + "|" + keywords;
    }

    default boolean supports(SearchContext context) { return true; }

    static <T> List<JobOfferRecord> collectOffers(List<T> items, Function<T, JobOfferRecord> mapper, int limit, Row row) {
        row.add(RECEIVED_OFFERS, items.size());
        var offers = new ArrayList<JobOfferRecord>();
        for (int index = 0; index < items.size(); index++) {
            T item = items.get(index);
            if (Thread.currentThread().isInterrupted()) break;
            if (offers.size() == limit) {
                row.add(OFFERS_OMITTED, items.size() - index);
                break;
            }
            JobOfferRecord offer;
            try {
                offer = item == null ? null : mapper.apply(item);
            } catch (IllegalArgumentException e) {
                offer = null;
            }
            if (offer == null || offer.title() == null || offer.title().isBlank() || !validUrl(offer.sourceUrl())) {
                row.increment(INVALID_OFFERS);
            } else {
                offers.add(offer);
            }
        }
        row.add(RETURNED_OFFERS, offers.size());
        return offers;
    }

    static boolean validUrl(String value) {
        if (value == null || value.length() > 2000) return false;
        try {
            var uri = java.net.URI.create(value);
            return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getPort() <= 65535
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
