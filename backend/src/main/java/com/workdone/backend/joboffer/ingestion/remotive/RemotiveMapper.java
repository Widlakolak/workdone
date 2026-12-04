package com.workdone.backend.joboffer.ingestion.remotive;

import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.IGNORE)
public abstract class RemotiveMapper {

    @Autowired
    protected TechStackExtractor techStackExtractor;

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "externalId", source = "id")
    @Mapping(target = "sourceDate", source = "publicationDate")
    @Mapping(target = "fingerprint", ignore = true)
    @Mapping(target = "title", source = "title")
    @Mapping(target = "companyName", source = "companyName")
    @Mapping(target = "sourceUrl", source = "url")
    @Mapping(target = "location", source = "candidateRequiredLocation")
    @Mapping(target = "rawDescription", source = "description")
    @Mapping(target = "salaryRange", source = "salary")
    @Mapping(target = "techStack", expression = "java(extractTechStack(dto))")
    @Mapping(target = "matchingScore", ignore = true)
    @Mapping(target = "priorityScore", ignore = true)
    @Mapping(target = "publishedAt", source = "publicationDate", qualifiedByName = "parseRemotiveDateTime")
    @Mapping(target = "sourceMetadata", expression = "java(sourceMetadata(dto))")
    @Mapping(target = "sourcePlatform", constant = "REMOTIVE")
    public abstract JobOfferRecord toDomain(RemotiveJobDto dto);

    protected SourceMetadata sourceMetadata(RemotiveJobDto dto) {
        return SourceMetadata.reported(dto.getCandidateRequiredLocation(), "REMOTE",
                SourceMetadata.single(dto.getJobType()), null, SourceMetadata.single(dto.getCategory()));
    }

    @Named("parseRemotiveDateTime")
    protected Instant parseRemotiveDateTime(String pubDate) {
        if (pubDate == null || pubDate.isBlank()) return null;
        try {
            return OffsetDateTime.parse(pubDate).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    protected List<String> extractTechStack(RemotiveJobDto dto) {
        return techStackExtractor.extract(dto.getTitle(), dto.getDescription());
    }
}
