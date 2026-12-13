package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.OfferContentBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ManualOfferNotificationTest {
    @Test
    void urlLessOfferHasNoExternalLinkAndUsesInternalDecisionTarget() {
        var id = UUID.fromString("12345678-4321-4321-4321-123456789012");
        var offer = JobOfferRecord.builder().id(id.toString()).title("Synthetic project").companyName("Example").build();
        var content = new OfferContentBuilder();
        var instant = content.buildInstantMessage(offer);
        assertThat(instant).doesNotContain("Link:", "null", id.toString());
        assertThat(content.buildDigestMessage(List.of(offer), OfferContentBuilder.DIGEST_HEADER)).doesNotContain("<null>", id.toString());
        assertThat(DiscordNotifier.instantPayload(instant, offer).toString())
                .contains("applied|id:" + id, "reject|id:" + id).doesNotContain("url=", "style=5");
        var linked = offer.withSourceUrl("https://jobs.test/linked");
        assertThat(content.buildInstantMessage(linked)).contains("Link: https://jobs.test/linked");
        assertThat(DiscordNotifier.instantPayload(instant, linked).toString()).contains("applied|https://jobs.test/linked");
    }
}
