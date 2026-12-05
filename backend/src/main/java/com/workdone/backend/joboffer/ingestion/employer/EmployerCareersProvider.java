package com.workdone.backend.joboffer.ingestion.employer;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import com.workdone.backend.joboffer.storage.OfferIdentity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.text.Normalizer;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static com.workdone.backend.common.util.ProviderErrorType.*;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.joboffer.ingestion.employer.EmployerBoardClient.PAGE_SIZE;
import static com.workdone.backend.joboffer.ingestion.employer.EmployerBoardRegistry.*;

@Component
@ConditionalOnProperty(prefix = "workdone.providers.employer-careers", name = "enabled", havingValue = "true")
class EmployerCareersProvider implements JobProvider.AvailabilityReporting {
    static final String SOURCE = "EMPLOYER_CAREERS";
    private static final int MAX_BOARDS = 6;
    private static final int MAX_REQUESTS = 12;
    private static final int MAX_RESULTS = 150;
    private static final long DEFAULT_THROTTLE_SECONDS = 120 * 60L;

    private final EmployerBoardRegistry registry;
    private final EmployerBoardPollStore polls;
    private final ProviderCallExecutor executor;
    private final EmployerBoardClient client;
    private final Clock clock;

    @Autowired
    EmployerCareersProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder builder,
                            @Value("${workdone.providers.employer-careers.boards:[]}") String boards,
                            EmployerBoardPollStore polls, ProviderCallExecutor executor, Clock clock) {
        this(builder, boards, polls, executor, clock, null);
    }

    EmployerCareersProvider(RestClient.Builder builder, String boards, EmployerBoardPollStore polls,
                            ProviderCallExecutor executor, Clock clock, URI testOrigin) {
        this.registry = EmployerBoardRegistry.parse(boards);
        this.polls = polls;
        this.executor = executor;
        this.clock = clock;
        this.client = new EmployerBoardClient(builder, testOrigin);
    }

    @Override public String sourceName() { return SOURCE; }

    @Override public Scope scope() { return Scope.GLOBAL; }

    @Override
    public boolean supports(SearchContext context) {
        return context.target() != SearchContext.Target.FREELANCE && context.resultLimit(1, 1) > 0;
    }

    @Override
    public String sourceOf(JobOfferRecord offer) {
        var metadata = offer.sourceMetadata();
        return metadata == null || metadata.employerPosting() == null ? null : metadata.employerPosting().boardKey();
    }

    @Override
    public List<JobOfferRecord> fetchPlanned(SearchPlanner.Request request, ProviderRunMetrics metrics) {
        return discover(request, metrics).offers();
    }

    @Override
    public Discovery discover(SearchPlanner.Request request, ProviderRunMetrics metrics) {
        return collect(request.criteria().stream().filter(this::supports).toList(), metrics);
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        return collect(supports(context) ? List.of(context) : List.of(), metrics).offers();
    }

    private Discovery collect(List<SearchContext> criteria, ProviderRunMetrics metrics) {
        if (criteria.isEmpty()) return new Discovery(List.of(), List.of());
        var summary = metrics.row(SOURCE, null);
        summary.add(CONFIGURED_BOARDS, registry.configured());
        summary.add(ENABLED_BOARDS, registry.enabled());
        summary.add(DISABLED_BOARDS, registry.disabled());
        summary.add(UNCONFIRMED_BOARDS, registry.unconfirmed());
        summary.add(INVALID_BOARDS, registry.invalid());
        if (registry.invalid() > 0) executor.recordError(SOURCE, summary, INVALID_CONFIGURATION);
        if (registry.unconfirmed() > 0) executor.recordError(SOURCE, summary, ACCESS_UNCONFIRMED);
        var due = polls.due(registry.ready());
        summary.add(DUE_BOARDS, due.size());
        summary.add(COOLDOWN_BOARDS, registry.ready().size() - due.size());
        summary.add(COOLDOWN_SKIPS, registry.ready().size() - due.size());

        var priorities = criteria.stream().flatMap(context -> context.keywords().stream()).map(EmployerCareersProvider::fold)
                .filter(term -> !term.isBlank() && term.length() <= 100).distinct().limit(64)
                .map(term -> Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(term) + "(?![\\p{L}\\p{N}_])")).toList();
        var offers = new ArrayList<JobOfferRecord>();
        var notices = new ArrayList<UnavailableListing>();
        int selected = 0;
        int requests = 0;
        for (int index = 0; index < due.size(); index++) {
            if (Thread.currentThread().isInterrupted() || selected >= MAX_BOARDS || requests >= MAX_REQUESTS
                    || offers.size() + notices.size() >= MAX_RESULTS) {
                summary.add(OMITTED_BOARDS, due.size() - index);
                break;
            }
            var board = due.get(index);
            var row = metrics.row(SOURCE, board.key());
            try {
                var reservation = polls.reserve(board);
                if (reservation == null) {
                    row.increment(COOLDOWN_BOARDS);
                    row.increment(COOLDOWN_SKIPS);
                    continue;
                }
                selected++;
                row.increment(SELECTED_BOARDS);
                long started = System.nanoTime();
                try {
                    int remaining = MAX_RESULTS - offers.size() - notices.size();
                    var picked = scan(board, reservation, Math.min(board.limit(), remaining), MAX_REQUESTS - requests, priorities, row);
                    for (var entry : picked) {
                        if (entry.offer() != null) {
                            offers.add(entry.offer());
                            row.increment(RETURNED_OFFERS);
                        } else {
                            notices.add(entry.notice());
                        }
                    }
                } finally {
                    requests += (int) row.count(REQUESTS);
                    row.addElapsed(started);
                }
            } catch (DataAccessException e) {
                executor.recordError(SOURCE, row, OTHER);
                summary.add(OMITTED_BOARDS, due.size() - index - 1);
                break;
            }
        }
        return new Discovery(offers, notices);
    }

    private List<Listing> scan(Board board, EmployerBoardPollStore.Reservation reservation, int limit,
                                      int requestsLeft, List<Pattern> priorities, Row row) {
        var first = read(board, 0, row);
        if (first == null) {
            row.increment(INCOMPLETE_SNAPSHOTS);
            return List.of();
        }

        var listings = new LinkedHashMap<ListingKey, Listing>();
        map(board, first, listings, row);
        int start = reservation.offset();
        boolean partial = first.partial();
        boolean canAdvance = true;
        boolean unseen = false;
        if (board.ats() == Ats.LEVER && first.items().size() == PAGE_SIZE) {
            if (requestsLeft < 2) {
                partial = true;
                canAdvance = false;
            } else if ((long) start + limit <= listings.size()) {
                unseen = true;
            } else {
                var second = read(board, PAGE_SIZE, row);
                if (second == null) {
                    partial = true;
                    canAdvance = false;
                } else {
                    if (repeats(first, second)) {
                        partial = true;
                        row.add(OFFERS_OMITTED, second.items().size());
                    } else {
                        map(board, second, listings, row);
                    }
                    partial |= second.items().size() == PAGE_SIZE;
                }
            }
        }

        var candidates = new ArrayList<>(listings.values());
        var slice = new ArrayList<Listing>(Math.min(limit, candidates.size()));
        int offset = candidates.isEmpty() ? 0 : start % candidates.size();
        for (int i = 0, count = Math.min(limit, candidates.size()); i < count; i++) {
            slice.add(candidates.get((offset + i) % candidates.size()));
        }
        slice.sort(Comparator.comparing(entry -> entry.offer() != null && !relevant(entry.offer(), priorities)));
        int nextOffset = candidates.isEmpty() ? 0 : (offset + slice.size()) % candidates.size();
        if (unseen) nextOffset = offset + slice.size();
        if (canAdvance && !Thread.currentThread().isInterrupted()) polls.succeeded(board, reservation, nextOffset);

        row.add(OFFERS_OMITTED, candidates.size() - slice.size());
        row.increment(partial || unseen || row.count(INVALID_OFFERS) != 0 || slice.size() < candidates.size()
                ? INCOMPLETE_SNAPSHOTS : COMPLETE_SNAPSHOTS);
        return slice;
    }

    private EmployerBoardClient.Page read(Board board, int offset, Row row) {
        if (!polls.originReady(board.origin())) {
            row.increment(COOLDOWN_SKIPS);
            return null;
        }
        try {
            var page = executor.executeReserved(SOURCE, row, () -> client.read(board, offset));
            row.increment(PAGES_FETCHED);
            row.add(RECEIVED_OFFERS, page.items().size());
            if (page.items().isEmpty()) row.increment(EMPTY_RESPONSES);
            long delay = ProviderCallExecutor.retryAfterSeconds(page.retryAfter(), clock.instant());
            if (delay > 0) polls.defer(board.origin(), delay);
            return page;
        } catch (RequestFailure failure) {
            long delay = ProviderCallExecutor.retryAfterSeconds(failure.retryAfter(), clock.instant());
            if (delay > 0 || failure.type() == RATE_LIMITED) {
                polls.defer(board.origin(), delay > 0 ? delay : DEFAULT_THROTTLE_SECONDS);
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (DataAccessException e) {
            throw e;
        } catch (Exception e) {
            return null;
        }
    }

    private static void map(Board board, EmployerBoardClient.Page page, LinkedHashMap<ListingKey, Listing> listings, Row row) {
        for (var item : page.items()) {
            if (Thread.currentThread().isInterrupted()) break;
            if (board.ats() == Ats.ASHBY && item.isObject() && !Boolean.TRUE.equals(AtsListings.flag(item, "isListed"))) {
                row.increment(UNLISTED_OFFERS);
                row.increment(OFFERS_OMITTED);
                String url = item.path("jobUrl").textValue();
                if (Boolean.FALSE.equals(AtsListings.flag(item, "isListed"))) {
                    String canonical = OfferIdentity.manualCanonicalUrl(url);
                    if (canonical != null) listings.put(new ListingKey(null, canonical),
                            new Listing(null, new UnavailableListing(url, board.identity(), board.key())));
                }
                continue;
            }
            var offer = switch (board.ats()) {
                case GREENHOUSE -> AtsListings.greenhouse(board, item);
                case LEVER -> AtsListings.lever(board, item);
                case ASHBY -> AtsListings.ashby(board, item);
            };
            if (offer == null) {
                row.increment(INVALID_OFFERS);
            } else if (listings.putIfAbsent(new ListingKey(offer.externalId(), OfferIdentity.manualCanonicalUrl(offer.sourceUrl())),
                    new Listing(offer, null)) != null) {
                row.increment(OFFERS_OMITTED);
            }
        }
    }

    private static boolean repeats(EmployerBoardClient.Page first, EmployerBoardClient.Page second) {
        var ids = new HashSet<String>();
        first.items().forEach(item -> {
            String id = AtsListings.id(item);
            if (id != null) ids.add(id);
        });
        boolean seen = false;
        for (var item : second.items()) {
            String id = AtsListings.id(item);
            if (id == null) continue;
            if (!ids.contains(id)) return false;
            seen = true;
        }
        return seen;
    }

    private static boolean relevant(JobOfferRecord offer, List<Pattern> priorities) {
        var title = fold(offer.title());
        return priorities.stream().anyMatch(pattern -> pattern.matcher(title).find());
    }

    private static String fold(String value) {
        return Normalizer.normalize(value.toLowerCase(Locale.ROOT).replace('ł', 'l'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
    }

    private record ListingKey(String id, String canonicalUrl) {}
    private record Listing(JobOfferRecord offer, UnavailableListing notice) {}
}
