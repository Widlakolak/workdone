package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.DIGEST;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OfferNotificationsTest {
    private static final String WEBHOOK = "https://discard.test/webhook";
    private final OfferStore store = mock(OfferStore.class);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();

    @Test
    void digestSkipsDecisionChangedAfterSelectionAndReservesOnlyRenderedOffers() {
        var eligible = candidate("eligible", 23);
        var rejected = candidate("became-rejected", 24);
        var offers = List.of(eligible, rejected);
        when(store.notificationCandidates(MatchingBand.DIGEST)).thenReturn(offers);
        when(store.reserveNotification(UUID.fromString(eligible.offer().id()), eligible.revisionId(), DIGEST)).thenReturn(true);
        http.expect(requestTo(WEBHOOK)).andExpect(content().string(containsString("/eligible")))
                .andExpect(content().string(not(containsString("/became-rejected")))).andRespond(withSuccess());

        notifications(true, true).digest();

        http.verify();
        verify(store).reserveNotification(UUID.fromString(rejected.offer().id()), rejected.revisionId(), DIGEST);
        verify(store).reserveNotification(UUID.fromString(eligible.offer().id()), eligible.revisionId(), DIGEST);
    }

    @Test
    void labelsReviewAndEmergencyWithoutChangingTheReservedRevision() {
        var review = candidate("review", 31);
        var emergency = candidate("emergency", 32);
        when(store.notificationCandidates(MatchingBand.DIGEST)).thenReturn(List.of(
                new OfferStore.NotificationCandidate(31, review.offer(), Eligibility.Outcome.REVIEW_REQUIRED),
                new OfferStore.NotificationCandidate(32, emergency.offer(), Eligibility.Outcome.EMERGENCY_ONLY)));
        when(store.reserveNotification(any(), anyLong(), eq(DIGEST))).thenReturn(true);
        http.expect(requestTo(WEBHOOK)).andExpect(content().string(containsString("[Do weryfikacji] review")))
                .andExpect(content().string(containsString("[Tryb awaryjny] emergency"))).andRespond(withSuccess());
        notifications(true, true).digest();
        http.verify();
        verify(store).reserveNotification(UUID.fromString(review.offer().id()), 31, DIGEST);
    }

    @Test
    void disabledTransportDoesNotReserveAnAttempt() {
        var eligible = candidate("eligible", 23);
        when(store.notificationCandidates(MatchingBand.DIGEST)).thenReturn(List.of(eligible));
        var notifications = notifications(false, false);
        notifications.instant(eligible.offer(), eligible.revisionId());
        notifications.digest();
        verify(store, never()).reserveNotification(any(), anyLong(), any());
        http.verify();
    }

    private OfferNotifications notifications(boolean instant, boolean digest) {
        var discord = new WorkDoneProperties.Discord(null, null, new WorkDoneProperties.Webhook(instant, WEBHOOK),
                new WorkDoneProperties.Webhook(digest, WEBHOOK));
        var properties = new WorkDoneProperties(null, null, null, discord, null, null);
        return new OfferNotifications(store, new DiscordNotifier(properties, new OfferContentBuilder(), builder));
    }

    private OfferStore.NotificationCandidate candidate(String slug, long revision) {
        return new OfferStore.NotificationCandidate(revision, JobOfferRecord.builder().id(UUID.randomUUID().toString())
                .sourceUrl("https://jobs.test/" + slug).title(slug).priorityScore(79.0).build());
    }
}
