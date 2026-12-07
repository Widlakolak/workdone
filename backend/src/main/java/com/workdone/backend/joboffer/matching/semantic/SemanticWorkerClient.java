package com.workdone.backend.joboffer.matching.semantic;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import jakarta.annotation.PreDestroy;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.workdone.backend.joboffer.matching.semantic.SemanticDiagnostic.Status.*;

@Component
public class SemanticWorkerClient implements AutoCloseable {
    private static final URI WORKER = URI.create("http://embedding-worker:8090");
    static final int MAX_BODY = 32 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final URI origin;
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1, work -> {
        var thread = new Thread(work, "semantic-http-deadline");
        thread.setDaemon(true);
        return thread;
    });
    private final CloseableHttpClient transport = HttpClients.custom()
            .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                    .setMaxConnTotal(1).setMaxConnPerRoute(1)
                    .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(1)).build()).build())
            .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                    .setHardCancellationEnabled(true).setConnectionRequestTimeout(Timeout.ofSeconds(1))
                    .setResponseTimeout(Timeout.ofSeconds(20)).build())
            .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement().disableContentCompression()
            .build();

    SemanticWorkerClient() { this(WORKER); }

    SemanticWorkerClient(URI origin) {
        if (!WORKER.equals(origin) && !("http".equals(origin.getScheme()) && "127.0.0.1".equals(origin.getHost())
                && origin.getPort() > 0 && origin.getPath().isEmpty() && origin.getUserInfo() == null
                && origin.getQuery() == null && origin.getFragment() == null))
            throw new IllegalArgumentException("Invalid test origin");
        this.origin = origin;
        deadlines.setRemoveOnCancelPolicy(true);
    }

    EmbeddingIdentity ready(Duration limit) {
        var result = exchange(new HttpGet(origin.resolve("/health/ready")), limit);
        if (result.size() != 2 || !"READY".equals(result.path("state").textValue())) throw new Failure(INCOMPATIBLE_RESPONSE);
        return identity(result.path("identity"));
    }

    Embedding embed(String input, Embedding.Purpose purpose, EmbeddingIdentity expected, Duration limit) {
        try {
            var post = new HttpPost(origin.resolve("/v1/embeddings"));
            byte[] raw = JSON.writeValueAsBytes(Map.of("input", input, "purpose", purpose.name(), "modelId", expected.modelId()));
            if (raw.length > MAX_BODY || input.codePointCount(0, input.length()) > 4000) throw new Failure(EMPTY_INPUT);
            post.setEntity(new ByteArrayEntity(raw, ContentType.APPLICATION_JSON));
            var result = exchange(post, limit);
            var identity = identity(result.path("identity"));
            var vector = result.path("vector");
            var count = result.path("tokenCount");
            var truncated = result.path("truncated");
            if (result.size() != 8 || !identity.equals(expected) || !purpose.name().equals(result.path("purpose").textValue())
                    || !expected.modelId().equals(result.path("modelId").textValue())
                    || !expected.representationVersion().equals(result.path("representationVersion").textValue())
                    || !result.path("dimensions").isInt() || result.path("dimensions").intValue() != expected.dimensions()
                    || !count.isInt() || !truncated.isBoolean() || !vector.isArray() || vector.size() != expected.dimensions())
                throw new Failure(INCOMPATIBLE_RESPONSE);
            var values = new float[vector.size()];
            for (int i = 0; i < values.length; i++) {
                if (!vector.get(i).isNumber()) throw new Failure(INCOMPATIBLE_RESPONSE);
                values[i] = vector.get(i).floatValue();
            }
            return new Embedding(identity, purpose, count.intValue(), truncated.booleanValue(), values);
        } catch (IOException | IllegalArgumentException error) {
            throw new Failure(INCOMPATIBLE_RESPONSE);
        }
    }

    private static EmbeddingIdentity identity(JsonNode node) {
        if (!node.isObject() || node.size() != 13 || !node.path("dimensions").isInt() || !node.path("maxTokens").isInt())
            throw new Failure(INCOMPATIBLE_RESPONSE);
        var fields = node.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!field.getKey().equals("dimensions") && !field.getKey().equals("maxTokens") && !field.getValue().isTextual())
                throw new Failure(INCOMPATIBLE_RESPONSE);
        }
        try {
            return JSON.treeToValue(node, EmbeddingIdentity.class);
        } catch (IOException | IllegalArgumentException e) {
            throw new Failure(INCOMPATIBLE_RESPONSE);
        }
    }

    private JsonNode exchange(HttpUriRequestBase request, Duration limit) {
        if (Thread.currentThread().isInterrupted()) throw new Failure(INTERRUPTED);
        if (limit.isZero() || limit.isNegative()) throw new Failure(TIMEOUT);
        var expired = new AtomicBoolean();
        var deadline = deadlines.schedule(() -> {
            expired.set(true);
            request.cancel();
        }, limit.toNanos(), TimeUnit.NANOSECONDS);
        try {
            var result = transport.execute(request, response -> {
                if (response.getCode() != 200 && response.getCode() != 503) {
                    request.cancel();
                    throw new Failure(INCOMPATIBLE_RESPONSE);
                }
                var entity = response.getEntity();
                if (entity == null || entity.getContentLength() > MAX_BODY
                        || !ContentType.APPLICATION_JSON.getMimeType().equals(entity.getContentType())) {
                    request.cancel();
                    throw new Failure(INCOMPATIBLE_RESPONSE);
                }
                byte[] raw = entity.getContent().readNBytes(MAX_BODY + 1);
                if (raw.length > MAX_BODY) {
                    request.cancel();
                    throw new Failure(INCOMPATIBLE_RESPONSE);
                }
                try {
                    var value = JSON.readTree(raw);
                    if (value == null || !value.isObject()) throw new Failure(INCOMPATIBLE_RESPONSE);
                    if (response.getCode() == 503) throw new Failure(switch (value.path("state").asText()) {
                        case "BUSY" -> BUSY;
                        case "MODEL_MISSING" -> MODEL_MISSING;
                        case "MODEL_INTEGRITY_FAILED" -> MODEL_INTEGRITY_FAILED;
                        case "INITIALIZING" -> INITIALIZING;
                        case "RUNTIME_UNAVAILABLE", "FAILED" -> RUNTIME_UNAVAILABLE;
                        default -> WORKER_UNAVAILABLE;
                    });
                    return value;
                } catch (IOException e) {
                    throw new Failure(INCOMPATIBLE_RESPONSE);
                }
            });
            if (Thread.currentThread().isInterrupted()) throw new Failure(INTERRUPTED);
            if (expired.get()) throw new Failure(TIMEOUT);
            return result;
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) throw new Failure(INTERRUPTED);
            throw new Failure(expired.get() || e instanceof SocketTimeoutException ? TIMEOUT : WORKER_UNAVAILABLE);
        } finally {
            deadline.cancel(false);
        }
    }

    @PreDestroy
    @Override public void close() throws IOException {
        deadlines.shutdownNow();
        transport.close();
    }

    static final class Failure extends RuntimeException {
        final SemanticDiagnostic.Status status;
        Failure(SemanticDiagnostic.Status status) {
            super(status.name(), null, false, false);
            this.status = status;
        }
    }
}
