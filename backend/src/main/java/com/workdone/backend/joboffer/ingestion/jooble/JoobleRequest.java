package com.workdone.backend.joboffer.ingestion.jooble;

import com.fasterxml.jackson.annotation.JsonProperty;

public record JoobleRequest(String keywords, String location, int page, @JsonProperty("ResultOnPage") int resultOnPage) {}
