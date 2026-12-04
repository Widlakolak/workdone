package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LocationSignalServiceTest {
    @Test
    void usesReportedRemoteModeWithoutRequiringOrInventingLocation() {
        var config = mock(DynamicConfigService.class);
        when(config.isAllowRemoteSearch()).thenReturn(true);
        var signals = new LocationSignalService(new LocationGuard(config));
        var unknown = JobOfferRecord.builder().title("Fixture role").build();
        assertThat(signals.isRemote(unknown)).isFalse();
        assertThat(signals.isRemoteFromLocation(unknown)).isFalse();

        var remote = unknown.withSourceMetadata(SourceMetadata.reported("Europe", "REMOTE", null, null, null));
        assertThat(signals.isRemote(remote)).isTrue();
        assertThat(signals.isRemoteFromLocation(remote)).isTrue();
        assertThat(signals.isAllowedLocation(remote)).isTrue();
        assertThat(remote.location()).isNull();
        assertThat(remote.sourceMetadata().candidateLocation()).isEqualTo("Europe");
    }
}
