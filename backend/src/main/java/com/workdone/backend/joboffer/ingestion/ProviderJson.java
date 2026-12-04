package com.workdone.backend.joboffer.ingestion;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.workdone.backend.common.util.ProviderErrorType.*;

public final class ProviderJson {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxTokenCount(100_000)
                    .maxStringLength(MAX_BYTES).build()).build());

    private ProviderJson() {}

    public static String httpsEndpoint(String value) {
        try {
            var uri = java.net.URI.create(value);
            if (uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && ("https".equalsIgnoreCase(uri.getScheme())
                    || "http".equalsIgnoreCase(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())))
                return value;
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // Report the configuration category without including the URL.
        }
        throw new IllegalArgumentException("Invalid provider endpoint");
    }

    public record Page<T>(List<T> items, Integer total) {}

    public static <T> Page<T> jobs(RestClient.RequestHeadersSpec<?> request, Class<T> type, String totalField)
            throws Exception {
        var task = new FutureTask<>(() -> request.accept(MediaType.APPLICATION_JSON)
                .exchange((outbound, response) -> {
                    int status = response.getStatusCode().value();
                    if (status != 200) throw RequestFailure.http(status, response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
                    MediaType media = response.getHeaders().getContentType();
                    if (media == null || !(MediaType.APPLICATION_JSON.includes(media)
                            || "application".equals(media.getType()) && media.getSubtype().endsWith("+json"))) {
                        throw new RequestFailure(UNEXPECTED_CONTENT_TYPE);
                    }
                    if (response.getHeaders().getContentLength() > MAX_BYTES) throw new RequestFailure(RESPONSE_TOO_LARGE);
                    byte[] body = response.getBody().readNBytes(MAX_BYTES + 1);
                    if (body.length > MAX_BYTES) throw new RequestFailure(RESPONSE_TOO_LARGE);
                    return decode(body, type, totalField);
                }));
        Thread.ofVirtual().start(task);
        try {
            return task.get(12, TimeUnit.SECONDS);
        } catch (InterruptedException | TimeoutException e) {
            task.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception failure) throw failure;
            throw new RequestFailure(OTHER);
        }
    }

    private static <T> Page<T> decode(byte[] body, Class<T> type, String totalField) {
        try {
            var root = JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(body);
            if (root == null || !root.path("jobs").isArray() || root.path("success").isBoolean() && !root.get("success").booleanValue())
                throw new RequestFailure(INVALID_RESPONSE);
            var total = root.path(totalField);
            var items = new ArrayList<T>();
            for (JsonNode job : root.path("jobs")) {
                try {
                    var id = job.path("id");
                    items.add(job.isObject() && (id.isMissingNode() || id.isNull() || id.isIntegralNumber() || id.isTextual())
                            ? JSON.treeToValue(job, type) : null);
                } catch (IOException | IllegalArgumentException e) {
                    items.add(null);
                }
            }
            return new Page<>(items, total.isIntegralNumber() && total.canConvertToInt() && total.intValue() >= 0
                    ? total.intValue() : null);
        } catch (IOException e) {
            throw new RequestFailure(INVALID_RESPONSE);
        }
    }
}
