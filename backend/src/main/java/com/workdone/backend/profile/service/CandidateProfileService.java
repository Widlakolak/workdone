package com.workdone.backend.profile.service;

import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
public class CandidateProfileService {

    private final CvAggregationService aggregationService;
    private final LocalHashEmbeddingModel localModel;
    private volatile float[] candidateVector;

    public CandidateProfileService(CvAggregationService aggregationService, LocalHashEmbeddingModel localModel) {
        this.aggregationService = aggregationService;
        this.localModel = localModel;
    }

    public synchronized boolean refreshProfile() {
        try {
            String text = aggregationService.buildMergedProfile();
            if (text.isBlank()) {
                candidateVector = null;
                return false;
            }
            candidateVector = localModel.embed(text);
            return true;
        } catch (RuntimeException e) {
            candidateVector = null;
            log.warn("Local profile refresh failed ({})", e.getClass().getSimpleName());
            return false;
        }
    }

    public float[] getCandidateVector() {
        if (candidateVector == null) {
            refreshProfile();
        }
        return candidateVector;
    }

    // CV metadata extraction is paused until a privacy-preserving representation is available.
    public List<String> getSuggestedKeywords() {
        return List.of();
    }

    public String getSeniority() {
        return null;
    }
}
