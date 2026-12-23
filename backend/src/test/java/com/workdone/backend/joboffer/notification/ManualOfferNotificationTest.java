package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.interaction.discord.DiscordOfferButtons;
import com.workdone.backend.common.util.OfferContentBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ManualOfferNotificationTest {
    @Test
    void keepsLongLinkAndHidesContactsCredentialsAndPaths() {
        var url = "https://jobs.test/" + "a".repeat(1650);
        var offer = JobOfferRecord.builder().title("Java ".repeat(100)).companyName("private@company.org")
                .location("C:\\Users\\private").rawDescription("private").sourceUrl(url).matchingScore(87d).build();
        var text = new OfferContentBuilder().buildInstantMessage(offer);
        assertThat(text).hasSizeLessThanOrEqualTo(2000).contains("87 pkt").endsWith(url).doesNotContain("private");
        assertThat(OfferContentBuilder.link("https://jobs.test/?access_token=secret")).isEmpty();
        assertThat(OfferContentBuilder.link("https://user:pass@jobs.test/")).isEmpty();
    }

    @Test
    void urlLessOfferHasNoExternalLinkAndUsesInternalDecisionTarget() {
        var id = UUID.fromString("12345678-4321-4321-4321-123456789012");
        var offer = JobOfferRecord.builder().id(id.toString()).title("Synthetic project").companyName("Example").build();
        var content = new OfferContentBuilder();
        var instant = content.buildInstantMessage(offer);
        assertThat(instant).doesNotContain("Link:", "null", id.toString());
        assertThat(content.buildDigestMessage(List.of(offer), OfferContentBuilder.DIGEST_HEADER)).doesNotContain("<null>", id.toString());
        assertThat(DiscordOfferButtons.decisions(id, 17).toString())
                .contains("applied|id:" + id + ":17", "reject|id:" + id + ":17").doesNotContain("url=", "style=5");
        var linked = offer.withSourceUrl("https://jobs.test/linked");
        assertThat(content.buildInstantMessage(linked)).contains("Link: https://jobs.test/linked");
    }
}
