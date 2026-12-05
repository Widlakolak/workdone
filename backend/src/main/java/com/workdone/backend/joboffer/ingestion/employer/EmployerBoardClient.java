package com.workdone.backend.joboffer.ingestion.employer;

import com.fasterxml.jackson.databind.JsonNode;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

import static com.workdone.backend.common.util.ProviderErrorType.INVALID_RESPONSE;
import static com.workdone.backend.joboffer.ingestion.employer.EmployerBoardRegistry.*;

final class EmployerBoardClient {
    static final int PAGE_SIZE = 50;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private final RestClient client;
    private final URI testOrigin;

    EmployerBoardClient(RestClient.Builder builder, URI testOrigin) {
        if (testOrigin != null && !("http".equals(testOrigin.getScheme()) && "127.0.0.1".equals(testOrigin.getHost())
                && testOrigin.getPort() > 0 && testOrigin.getPort() <= 65535 && "".equals(testOrigin.getRawPath())
                && testOrigin.getRawQuery() == null && testOrigin.getRawFragment() == null && testOrigin.getRawUserInfo() == null))
            throw new IllegalArgumentException("Invalid employer test origin");
        this.testOrigin = testOrigin;
        this.client = builder.clone().build();
    }

    Page read(Board board, int offset) throws Exception {
        return ProviderJson.read(client.get().uri(uri(board, offset)), MAX_BYTES, (root, headers) -> {
            var items = board.ats() == Ats.LEVER ? root : root.path("jobs");
            if (!items.isArray() || board.ats() == Ats.LEVER && items.size() > PAGE_SIZE) throw new RequestFailure(INVALID_RESPONSE);
            var total = root.path("meta").path("total");
            boolean partial = board.ats() == Ats.GREENHOUSE && total.isIntegralNumber()
                    && total.bigIntegerValue().compareTo(java.math.BigInteger.valueOf(items.size())) > 0;
            return new Page(items, headers.getFirst(HttpHeaders.RETRY_AFTER), partial);
        });
    }

    URI uri(Board board, int offset) {
        String origin = switch (board.origin()) {
            case GREENHOUSE -> "https://boards-api.greenhouse.io";
            case LEVER_GLOBAL -> "https://api.lever.co";
            case LEVER_EU -> "https://api.eu.lever.co";
            case ASHBY -> "https://api.ashbyhq.com";
        };
        var uri = UriComponentsBuilder.fromUri(testOrigin == null ? URI.create(origin) : testOrigin);
        switch (board.ats()) {
            case GREENHOUSE -> uri.pathSegment("v1", "boards", board.slug(), "jobs").queryParam("content", "true");
            case LEVER -> uri.pathSegment("v0", "postings", board.slug()).queryParam("mode", "json")
                    .queryParam("skip", offset).queryParam("limit", PAGE_SIZE);
            case ASHBY -> uri.pathSegment("posting-api", "job-board", board.slug()).queryParam("includeCompensation", "true");
        }
        return uri.build().encode().toUri();
    }

    record Page(JsonNode items, String retryAfter, boolean partial) {}
}
