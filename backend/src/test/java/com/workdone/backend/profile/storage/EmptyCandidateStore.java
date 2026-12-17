package com.workdone.backend.profile.storage;

import com.workdone.backend.profile.domain.CandidateDocuments.Observation;
import com.workdone.backend.profile.domain.CandidateDocuments.ApplicationDocument;
import com.workdone.backend.profile.domain.CandidateDocuments.Classification;
import com.workdone.backend.profile.domain.CandidateDocuments.Revision;
import com.workdone.backend.profile.domain.CandidateDocuments.ScanResult;
import com.workdone.backend.profile.domain.CandidateDocuments.Source;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@Profile("test")
public class EmptyCandidateStore implements CandidateStore {
    @Override public Optional<Draft> draft() { return Optional.empty(); }
    @Override public Optional<Pointer> active() { return Optional.empty(); }
    @Override public List<Source> sources(int limit, int offset) { return List.of(); }
    @Override public List<Summary> history(int limit, int before) { return List.of(); }
    @Override public boolean hasRevision(String hash) { return false; }
    @Override public Draft edit(Edit edit) { throw new UnsupportedOperationException(); }
    @Override public ScanResult saveScan(long expectedRevision, List<Observation> observations) { throw new UnsupportedOperationException(); }
    @Override public Revision documentRevision(UUID id) { throw new UnsupportedOperationException(); }
    @Override public List<ApplicationDocument> applicationDocuments() { return List.of(); }
    @Override public void confirmClassification(UUID revisionId, Classification classification) { throw new UnsupportedOperationException(); }
    @Override public Pointer approve(Approval approval) { throw new UnsupportedOperationException(); }
    @Override public Pointer restore(int version, Restore restore) { throw new UnsupportedOperationException(); }
    @Override public Version version(int version) { throw new UnsupportedOperationException(); }
}
