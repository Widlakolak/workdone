package com.workdone.backend.joboffer.matching.semantic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static com.workdone.backend.joboffer.matching.semantic.Embedding.Purpose.QUERY;
import static com.workdone.backend.joboffer.matching.semantic.SemanticDiagnostic.Status.*;
import static org.assertj.core.api.Assertions.*;

class SemanticWorkerClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final EmbeddingIdentity identity = SemanticServiceTest.identity('a');
    private final AtomicInteger calls = new AtomicInteger();
    private HttpServer server;
    private SemanticWorkerClient client;
    private Duration deadline = Duration.ofSeconds(2);
    private volatile byte[] response;
    private volatile int status = 200;
    private volatile long delay;
    private volatile boolean redirect;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            try (exchange) {
                if (delay > 0) TimeUnit.MILLISECONDS.sleep(delay);
                byte[] body = response;
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                if (redirect) exchange.getResponseHeaders().set("Location", "/elsewhere");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        client = new SemanticWorkerClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    @AfterEach
    void stop() throws Exception {
        client.close();
        server.stop(0);
    }

    @Test
    void acceptsOnlyPinnedIdentityAndUnitVector() throws Exception {
        response = JSON.writeValueAsBytes(Map.of("state", "READY", "identity", identity));
        assertThat(client.ready(deadline)).isEqualTo(identity);
        response = JSON.writeValueAsBytes(valid());
        var result = client.embed("Łączenie usług", QUERY, identity, deadline);
        assertThat(result.tokenCount()).isEqualTo(9);
        assertThat(result.cosine(result)).isEqualTo(1);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void rejectsMalformedIdentityDimensionValuesAndJsonWithoutRetries() throws Exception {
        for (UnaryOperator<ObjectNode> change : java.util.List.<UnaryOperator<ObjectNode>>of(
                body -> body.put("modelId", "other"),
                body -> body.put("representationVersion", "other"),
                body -> body.put("dimensions", 1024),
                body -> body.set("identity", JSON.valueToTree(SemanticServiceTest.identity('b'))),
                body -> body.set("vector", JSON.createArrayNode().add(1)),
                body -> { body.withArray("vector").set(0, JSON.getNodeFactory().numberNode(2)); return body; }
        )) {
            response = JSON.writeValueAsBytes(change.apply(valid()));
            assertFailure(INCOMPATIBLE_RESPONSE);
        }
        for (String invalid : java.util.List.of("junk", "{\"a\":1,\"a\":2}", "{}{}", "{\"vector\":[NaN]}",
                "{\"vector\":[Infinity]}", new String(JSON.writeValueAsBytes(valid()), StandardCharsets.UTF_8)
                        .replace("[1.0,0.0", "[1e300,0.0"), "x".repeat(SemanticWorkerClient.MAX_BODY + 1))) {
            response = invalid.getBytes(StandardCharsets.UTF_8);
            assertFailure(INCOMPATIBLE_RESPONSE);
        }
        assertThat(calls.get()).isEqualTo(13);
    }

    @Test
    void mapsStartupFailureAndRejectsRedirectThenBoundsSlowConnection() throws Exception {
        response = "{\"state\":\"MODEL_INTEGRITY_FAILED\"}".getBytes(StandardCharsets.UTF_8);
        status = 503;
        assertThatThrownBy(() -> client.ready(deadline)).isInstanceOfSatisfying(SemanticWorkerClient.Failure.class,
                failure -> assertThat(failure.status).isEqualTo(MODEL_INTEGRITY_FAILED));
        status = 307;
        redirect = true;
        assertFailure(INCOMPATIBLE_RESPONSE);
        status = 200;
        delay = 450;
        deadline = Duration.ofMillis(150);
        assertFailure(TIMEOUT);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void handlesConnectionFailureAndInterruption() {
        server.stop(0);
        assertFailure(WORKER_UNAVAILABLE);
        Thread.currentThread().interrupt();
        try {
            assertFailure(INTERRUPTED);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private ObjectNode valid() {
        return JSON.valueToTree(Map.of("identity", identity, "modelId", identity.modelId(), "dimensions", 384,
                "representationVersion", identity.representationVersion(), "purpose", QUERY.name(),
                "tokenCount", 9, "truncated", false, "vector", SemanticServiceTest.vector(identity, QUERY).vector()));
    }

    private void assertFailure(SemanticDiagnostic.Status expected) {
        assertThatThrownBy(() -> client.embed("Łączenie usług", QUERY, identity, deadline))
                .isInstanceOfSatisfying(SemanticWorkerClient.Failure.class,
                        failure -> assertThat(failure.status).isEqualTo(expected));
    }
}
