package com.workdone.backend.joboffer.ingestion.jobicy;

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
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Przerabiam DTO-sy z Jobicy na mój wewnętrzny format. 
 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.IGNORE)
public abstract class JobicyMapper {

    @Autowired
    protected TechStackExtractor techStackExtractor;

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "externalId", source = "id")
    @Mapping(target = "sourceDate", source = "pubDate")
    @Mapping(target = "rawSalary", expression = "java(rawSalary(dto))")
    @Mapping(target = "fingerprint", ignore = true)
    @Mapping(target = "title", source = "jobTitle")
    @Mapping(target = "companyName", source = "companyName")
    @Mapping(target = "sourceUrl", source = "url")
    @Mapping(target = "location", source = "jobGeo")
    @Mapping(target = "rawDescription", source = "jobDescription")
    @Mapping(target = "salaryRange", expression = "java(formatSalary(dto))")
    @Mapping(target = "techStack", expression = "java(extractTechStack(dto))")
    @Mapping(target = "matchingScore", ignore = true)
    @Mapping(target = "priorityScore", ignore = true)
    @Mapping(target = "publishedAt", source = "pubDate", qualifiedByName = "parseDateTime")
    @Mapping(target = "sourceMetadata", expression = "java(sourceMetadata(dto))")
    @Mapping(target = "sourcePlatform", constant = "JOBICY")
    public abstract JobOfferRecord toDomain(JobicyJobDto dto);

    protected SourceMetadata sourceMetadata(JobicyJobDto dto) {
        return SourceMetadata.reported(dto.getJobGeo(), "REMOTE", SourceMetadata.labels(dto.getJobType()),
                "Any".equalsIgnoreCase(dto.getJobLevel()) ? null : dto.getJobLevel(), SourceMetadata.labels(dto.getJobIndustry()));
    }

    @Named("parseDateTime")
    protected Instant parseDateTime(String pubDate) {
        if (pubDate == null || pubDate.isBlank()) return null;
        try {
            return OffsetDateTime.parse(pubDate, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
        } catch (Exception e) {
            return null;
        }
    }

    protected Map<String, String> rawSalary(JobicyJobDto dto) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("salaryMin", dto.getSalaryMin());
        fields.put("salaryMax", dto.getSalaryMax());
        fields.put("salaryCurrency", dto.getSalaryCurrency());
        fields.put("salaryPeriod", dto.getSalaryPeriod());
        fields.values().removeIf(java.util.Objects::isNull);
        return fields.isEmpty() ? null : fields;
    }

    protected String formatSalary(JobicyJobDto dto) {
        if (dto.getSalaryMin() == null && dto.getSalaryMax() == null) return null;
        
        StringBuilder sb = new StringBuilder();
        if (dto.getSalaryMin() != null) sb.append(dto.getSalaryMin());
        if (dto.getSalaryMin() != null && dto.getSalaryMax() != null) sb.append(" - ");
        if (dto.getSalaryMax() != null) sb.append(dto.getSalaryMax());
        if (dto.getSalaryCurrency() != null) sb.append(" ").append(dto.getSalaryCurrency());
        if (dto.getSalaryPeriod() != null) sb.append(" / ").append(dto.getSalaryPeriod());
        
        return sb.toString();
    }

    protected List<String> extractTechStack(JobicyJobDto dto) {
        // Tu też leci TechStackExtractor, jedna lista technologii do pilnowania
        return techStackExtractor.extract(dto.getJobTitle(), dto.getJobDescription());
    }
}
