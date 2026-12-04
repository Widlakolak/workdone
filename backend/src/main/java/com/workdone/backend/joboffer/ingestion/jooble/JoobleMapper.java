package com.workdone.backend.joboffer.ingestion.jooble;

import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

/**
 * Surowe dane z API Jooble na wewnętrzny model JobOfferRecord.
 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.IGNORE)
public abstract class JoobleMapper {

    @Autowired
    protected TechStackExtractor techStackExtractor;

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "externalId", source = "id")
    @Mapping(target = "fingerprint", ignore = true)
    @Mapping(target = "title", source = "title", defaultValue = "")
    @Mapping(target = "companyName", source = "company")
    @Mapping(target = "sourceUrl", source = "link")
    @Mapping(target = "location", source = "location")
    @Mapping(target = "rawDescription", source = "snippet", defaultValue = "")
    @Mapping(target = "salaryRange", source = "salary")
    @Mapping(target = "techStack", expression = "java(extractTechStack(job))")
    @Mapping(target = "matchingScore", ignore = true)
    @Mapping(target = "priorityScore", ignore = true)
    @Mapping(target = "sourceDate", source = "updated")
    @Mapping(target = "sourceMetadata", expression = "java(sourceMetadata(job))")
    @Mapping(target = "sourcePlatform", constant = "JOOBLE")
    public abstract JobOfferRecord toDomain(JoobleResponse.JoobleJob job);

    protected SourceMetadata sourceMetadata(JoobleResponse.JoobleJob job) {
        return new SourceMetadata(null, null, null, SourceMetadata.single(job.type()), null, null, job.updated());
    }

    protected List<String> extractTechStack(JoobleResponse.JoobleJob job) {
        // Używam teraz centralnego ekstraktora, żeby nie duplikować listy słów kluczowych
        return techStackExtractor.extract(job.title(), job.snippet());
    }
}
