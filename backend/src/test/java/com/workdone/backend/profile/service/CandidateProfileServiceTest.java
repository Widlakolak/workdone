package com.workdone.backend.profile.service;

import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.parser.DocumentInventory;
import com.workdone.backend.profile.storage.CandidateConflict;
import com.workdone.backend.profile.storage.CandidateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.workdone.backend.profile.domain.CandidateFact.*;
import static com.workdone.backend.profile.domain.CandidateReview.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CandidateProfileServiceTest {
    @TempDir Path directory;

    @Test
    void representsOnlyApprovedFactsWithDeterministicImmutableLocalVectors() {
        CandidateStore store = mock(CandidateStore.class);
        var local = new LocalHashEmbeddingModel();
        var service = service(store, mock(DocumentInventory.class), local);
        assertThat(service.approvedRepresentation()).isEmpty();
        when(store.active()).thenReturn(Optional.of(new CandidateStore.Pointer(2, 1)));
        var commercial = explicit(new CandidateFact.Skill("java", List.of("Java"), SkillCategory.LANGUAGE,
                Context.COMMERCIAL, null, null), Decision.ACCEPTED);
        var project = explicit(new CandidateFact.Skill("java", List.of("Java"), SkillCategory.LANGUAGE,
                Context.PERSONAL_PROJECT, null, null), Decision.ACCEPTED);
        var approved = List.of(commercial, project);
        when(store.version(2)).thenReturn(new CandidateStore.Version(2, 1, 1, Instant.EPOCH, approved));
        var representation = service.approvedRepresentation().orElseThrow();
        assertThat(representation.version()).isEqualTo(2);
        assertThat(representation.vector()).hasSize(1024);
        var original = representation.vector();
        representation.vector()[0] = 77;
        assertThat(service.approvedRepresentation().orElseThrow().vector()).containsExactly(original);
        assertThat(CandidateReview.matchingText(List.of(project, commercial))).isEqualTo(CandidateReview.matchingText(approved))
                .contains("commercial", "personal_project");
        assertThat(CandidateReview.matchingText(List.of(project, explicit(new CandidateFact.Language("English", Proficiency.C2),
                Decision.REJECTED)))).doesNotContain("angielski");
        assertThatIllegalArgumentException().isThrownBy(() -> new CandidateFact.Project(
                "Synthetic", "Person fixture@example.test", null, null, null));
        verify(store, times(1)).version(2);
    }

    @Test
    void concurrentScanAndApprovalAreRejectedAndFailureKeepsTheActivePointer() throws Exception {
        var store = mock(CandidateStore.class);
        var inventory = mock(DocumentInventory.class);
        var pointer = new CandidateStore.Pointer(1, 1);
        when(store.active()).thenReturn(Optional.of(pointer));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(inventory.scan(any(), any())).thenAnswer(call -> {
            entered.countDown();
            release.await();
            throw new java.io.IOException("Private marker");
        });
        var service = service(store, inventory, new LocalHashEmbeddingModel());
        assertThat(service.initiateScan().state()).isEqualTo(CandidateProfileService.ScanState.RUNNING);
        try {
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(service::initiateScan).isInstanceOf(CandidateConflict.class);
            assertThatThrownBy(() -> service.approve(new CandidateStore.Approval(1L, 1L))).isInstanceOf(CandidateConflict.class);
        } finally {
            release.countDown();
        }
        for (int i = 0; i < 100 && service.scanStatus().state() == CandidateProfileService.ScanState.RUNNING; i++) {
            Thread.sleep(10);
        }
        assertThat(service.scanStatus().state()).isEqualTo(CandidateProfileService.ScanState.FAILED);
        assertThat(service.status().active()).isEqualTo(pointer);
        verify(store, never()).saveScan(anyLong(), anyList());
    }

    private CandidateProfileService service(CandidateStore store, DocumentInventory inventory, LocalHashEmbeddingModel local) {
        return new CandidateProfileService(store, inventory, local, new WorkDoneProperties(
                new WorkDoneProperties.Profile(directory.toString()), null, null, null, null, null));
    }

    private static Entry explicit(CandidateFact fact, Decision decision) {
        return new Entry(fact, List.of(new Evidence(Origin.OWNER, null)), decision);
    }
}
