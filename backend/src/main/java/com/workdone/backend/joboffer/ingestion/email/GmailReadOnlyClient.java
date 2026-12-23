package com.workdone.backend.joboffer.ingestion.email;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure.ResponseIssue;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.CompletedAlert;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Read-only Gmail access for bounded probes and imports. */
public final class GmailReadOnlyClient {
    private static final String BASE = "https://gmail.googleapis.com/gmail/v1/users/me";
    private static final URI TOKEN_ENDPOINT = URI.create("https://oauth2.googleapis.com/token");
    private static final String SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
    private static final String LABEL = "WorkDone/Oferty";
    static final int MAX_MESSAGES = 5;
    private static final Pattern PAGE_TOKEN = Pattern.compile("[!-~]{1,2048}");
    private static final int MAX_TOKEN_FILE = 16 * 1024;
    private static final int MAX_HTML_CHARS = 256 * 1024;
    private static final int MAX_HTML_DATA = 1400000;
    private static final int MAX_MESSAGE_RESPONSE = 4 * 1024 * 1024;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,256}");
    private static final Pattern MAILBOX = Pattern.compile("^[^<>\\r\\n,;]*<\\s*([^<>\\s]+)\\s*>$");
    private static final Pattern CHARSET = Pattern.compile("(?i)(?:^|;)\\s*charset\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))");

    private final Clock clock;
    private final RestClient http;

    public GmailReadOnlyClient(RestClient http) {
        this(http, Clock.systemUTC());
    }

    GmailReadOnlyClient(RestClient http, Clock clock) {
        this.clock = clock;
        this.http = http;
    }

    /** Counts occurrences across messages, not unique jobs or verified recommendations. */
    public record Report(int messages, int rejected, int unsupportedMime, int noLeads,
                         int recognized, int leadOccurrences, int withCompanyAndLocation,
                         boolean moreMessages) {}

    public static final class Failure extends RuntimeException {
        private final Integer httpStatus;
        private final ResponseIssue responseIssue;
        private final String retryAfter;

        private Failure(String code) {
            this(code, null, null, null);
        }

        private Failure(String code, Integer httpStatus, ResponseIssue responseIssue, String retryAfter) {
            super(code);
            this.httpStatus = httpStatus;
            this.responseIssue = responseIssue;
            this.retryAfter = retryAfter;
        }

        public String code() { return getMessage(); }
        public Integer httpStatus() { return httpStatus; }
        public ResponseIssue responseIssue() { return responseIssue; }
        String retryAfter() { return retryAfter; }
        boolean rateLimited() { return Integer.valueOf(429).equals(httpStatus); }
        boolean savedTokenRejected() { return "SAVED_PAGE_TOKEN_REJECTED".equals(code()); }

        static Failure repeatedPageToken() { return new Failure("REPEATED_PAGE_TOKEN"); }
    }

    public Report probe(Path tokenFile, int limit) {
        if (limit < 1 || limit > MAX_MESSAGES) throw new Failure("INVALID_LIMIT");
        var mailbox = open(tokenFile, new IndeedJobAlertParser());
        var page = mailbox.list(limit, null);
        int rejected = 0, unsupportedMime = 0, noLeads = 0, recognized = 0, leads = 0, complete = 0;
        for (String id : page.ids()) {
            var alert = mailbox.readAlert(id);
            if (alert.isEmpty()) {
                rejected++;
                continue;
            }
            switch (alert.get().outcome()) {
                case UNSUPPORTED_MIME -> unsupportedMime++;
                case NO_LEADS -> noLeads++;
                case PARSED -> {
                    recognized++;
                    var parsed = alert.get().leads();
                    leads += parsed.size();
                    complete += (int) parsed.stream().filter(l -> l.company() != null && l.location() != null).count();
                }
            }
        }
        return new Report(page.ids().size(), rejected, unsupportedMime, noLeads, recognized, leads, complete,
                page.nextToken() != null);
    }

    Mailbox open(Path tokenFile, EmailAlertParser parser) {
        String access = refresh(readCredentials(tokenFile));
        String label = findLabel(get(access, BASE + "/labels?fields=labels%28id%2Cname%29", 512 * 1024, "LABELS"));
        return new Mailbox(access, label, parser);
    }

    GmailReadOnlyClient measured(GmailAlertImporter.Counts counts) {
        var client = http.mutate().requestInterceptor((request, body, execution) -> {
            if (TOKEN_ENDPOINT.equals(request.getURI())) counts.refreshAttempts++;
            else counts.apiAttempts++;
            var response = execution.execute(request, body);
            if (response.getStatusCode().value() == 429) counts.responses429++;
            return response;
        }).build();
        return new GmailReadOnlyClient(client, clock);
    }

    record Page(List<String> ids, String nextToken, Long resultSizeEstimate) {}

    static String checkedPageToken(String token) {
        if (token != null && !PAGE_TOKEN.matcher(token).matches()) throw new Failure("INVALID_PAGE_TOKEN");
        return token;
    }

    final class Mailbox {
        private final String access;
        private final String label;
        private final EmailAlertParser parser;
        private final String senderQuery;

        private Mailbox(String access, String label, EmailAlertParser parser) {
            this.access = access;
            this.label = label;
            this.parser = parser;
            this.senderQuery = parser.senders().stream().map(sender -> "from:" + sender)
                    .collect(Collectors.joining(" OR "))
                    + (parser.maxAgeDays() > 0 ? " newer_than:" + parser.maxAgeDays() + "d" : "");
        }

        Page list(int limit, String token) {
            return list(limit, token, false);
        }

        Page list(int limit, String token, boolean resuming) {
            String continuation = token == null ? "" : "&pageToken=" + encode(checkedPageToken(token));
            JsonNode page = get(access, BASE + "/messages?labelIds=" + encode(label)
                    + "&q=" + encode(senderQuery) + "&maxResults=" + limit + "&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate"
                    + continuation, 32 * 1024, resuming && token != null ? "RESUME" : "LIST");
            JsonNode items = page.path("messages");
            if ((!items.isMissingNode() && !items.isArray()) || items.size() > limit) throw new Failure("INVALID_LIST");
            var ids = new HashSet<String>();
            var ordered = new ArrayList<String>();
            for (JsonNode item : items) {
                String id = checkedId(item.path("id"), "INVALID_ID");
                if (!ids.add(id)) throw new Failure("DUPLICATE_MESSAGE_ID");
                ordered.add(id);
            }
            String next = page.path("nextPageToken").isTextual() ? page.path("nextPageToken").textValue() : null;
            if (page.has("nextPageToken") && (next == null || next.isBlank())) throw new Failure("INVALID_PAGE_TOKEN");
            var estimate = page.path("resultSizeEstimate");
            return new Page(List.copyOf(ordered), next,
                    estimate.isIntegralNumber() && estimate.canConvertToLong() && estimate.longValue() >= 0
                            ? estimate.longValue() : null);
        }

        Optional<CompletedAlert> readAlert(String id) {
            if (!ID.matcher(id).matches()) throw new Failure("INVALID_ID");
            String fields = "id%2ClabelIds%2Cpayload%2CinternalDate";
            JsonNode message = get(access, BASE + "/messages/" + id + "?format=full&fields=" + fields,
                    MAX_MESSAGE_RESPONSE, "MESSAGE");
            if (parser.maxAgeDays() > 0) {
                String date = message.path("internalDate").asText();
                if (!date.matches("[0-9]{1,18}")) return Optional.empty();
                long received = Long.parseLong(date);
                long now = clock.millis();
                if (received > now || received < now - Duration.ofDays(parser.maxAgeDays()).toMillis()) {
                    return Optional.empty();
                }
            }
            JsonNode payload = message.path("payload");
            String sender = senderAddress(payload);
            if (!id.equals(message.path("id").asText()) || !containsLabel(message.path("labelIds"), label)
                    || !parser.acceptsSender(sender)) {
                return Optional.empty();
            }
            var html = new ArrayList<String>();
            collectHtml(payload, html, 0);
            var result = parser.parseCompleted(sender, html.size() == 1 ? html.getFirst() : null);
            String date = message.path("internalDate").asText();
            if (!date.matches("[0-9]{1,14}") || Long.parseLong(date) > clock.millis()) return result;
            return result.map(alert -> alert.received(java.time.Instant.ofEpochMilli(Long.parseLong(date))));
        }
    }

    private static JsonNode readCredentials(Path path) {
        try (var input = Files.newInputStream(path)) {
            byte[] data = input.readNBytes(MAX_TOKEN_FILE + 1);
            if (data.length > MAX_TOKEN_FILE) throw new Failure("INVALID_TOKEN_FILE");
            JsonNode root = new ObjectMapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(data);
            if (root == null || !root.isObject()) throw new Failure("INVALID_TOKEN_FILE");
            JsonNode scopes = root.path("scopes");
            if (!scopes.isArray() || scopes.size() != 1 || !SCOPE.equals(scopes.get(0).asText())) {
                throw new Failure("UNEXPECTED_TOKEN_SCOPE");
            }
            return root;
        } catch (Failure e) {
            throw e;
        } catch (Exception e) {
            throw new Failure("INVALID_TOKEN_FILE");
        }
    }

    private String refresh(JsonNode credentials) {
        // Never trust a token_uri supplied by a local file, nor use its cached access token.
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", secret(credentials, "client_id", "INVALID_TOKEN_FILE"));
        form.add("client_secret", secret(credentials, "client_secret", "INVALID_TOKEN_FILE"));
        form.add("refresh_token", secret(credentials, "refresh_token", "INVALID_TOKEN_FILE"));
        form.add("grant_type", "refresh_token");
        JsonNode response = read(http.post().uri(TOKEN_ENDPOINT).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form), 32 * 1024, "REFRESH");
        if (!"Bearer".equalsIgnoreCase(response.path("token_type").asText())
                || response.has("scope") && !SCOPE.equals(response.path("scope").asText())) {
            throw new Failure("UNEXPECTED_REFRESH_SCOPE_OR_TYPE");
        }
        return secret(response, "access_token", "INVALID_REFRESH_RESPONSE");
    }

    private JsonNode get(String access, String url, int maxBytes, String stage) {
        return read(http.get().uri(URI.create(url)).headers(h -> h.setBearerAuth(access)), maxBytes, stage);
    }

    private static JsonNode read(RestClient.RequestHeadersSpec<?> request, int maxBytes, String stage) {
        try {
            JsonNode root = ProviderJson.read(request, maxBytes, (json, headers) -> json, (outbound, response) -> {
                if ("RESUME".equals(stage) && response.getStatusCode().value() == 400
                        && rejectedPageToken(response.getBody().readNBytes(8193))) {
                    throw new Failure("SAVED_PAGE_TOKEN_REJECTED", 400, null, null);
                }
            });
            if (!root.isObject()) throw RequestFailure.invalidResponse(ResponseIssue.INVALID_JSON_SHAPE);
            return root;
        } catch (Failure e) {
            throw e;
        } catch (RequestFailure e) {
            String operation = "RESUME".equals(stage) ? "LIST" : stage;
            throw new Failure(operation + "_" + e.type().name(), e.httpStatus(), e.responseIssue(), e.retryAfter());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(stage + "_INTERRUPTED");
        } catch (TimeoutException e) {
            throw new Failure(stage + "_TIMEOUT");
        } catch (Exception e) {
            // HTTP and JSON exceptions may include private URLs, headers or message bodies.
            throw new Failure(stage + "_FAILED");
        }
    }

    // A generic INVALID_ARGUMENT can also mean a bad query. Never retain the error body.
    private static boolean rejectedPageToken(byte[] body) {
        if (body.length > 8192) return false;
        try {
            var error = new ObjectMapper().readTree(body).path("error");
            for (var detail : error.path("errors")) {
                if ("pageToken".equals(detail.path("location").asText())) return true;
            }
            String message = error.path("message").asText().toLowerCase(java.util.Locale.ROOT);
            return (message.contains("invalid") || message.contains("expired"))
                    && (message.contains("pagetoken") || message.contains("page token") || message.contains("page_token"));
        } catch (java.io.IOException ignored) {
            return false;
        }
    }

    private static String findLabel(JsonNode root) {
        String id = null;
        if (!root.path("labels").isArray()) throw new Failure("INVALID_LABELS");
        for (JsonNode label : root.path("labels")) {
            if (!LABEL.equals(label.path("name").asText())) continue;
            if (id != null) throw new Failure("AMBIGUOUS_LABEL");
            id = checkedId(label.path("id"), "INVALID_LABEL_ID");
        }
        if (id == null) throw new Failure("LABEL_NOT_FOUND");
        return id;
    }

    private static String checkedId(JsonNode node, String code) {
        if (!node.isTextual() || !ID.matcher(node.textValue()).matches()) throw new Failure(code);
        return node.textValue();
    }

    private static String secret(JsonNode node, String field, String category) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || !value.textValue().matches("[!-~]{1,4096}")) throw new Failure(category);
        return value.textValue();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static boolean containsLabel(JsonNode labels, String id) {
        if (!labels.isArray()) return false;
        for (JsonNode label : labels) if (id.equals(label.asText())) return true;
        return false;
    }

    private static List<String> headers(JsonNode part, String name) {
        var values = new ArrayList<String>();
        if (!part.path("headers").isArray()) return values;
        for (JsonNode header : part.path("headers")) {
            if (name.equalsIgnoreCase(header.path("name").asText()) && header.path("value").isTextual()) {
                values.add(header.path("value").asText());
            }
        }
        return values;
    }

    private static String senderAddress(JsonNode part) {
        var from = headers(part, "From");
        if (from.size() != 1) return null;
        String value = from.getFirst().strip();
        var mailbox = MAILBOX.matcher(value);
        return mailbox.matches() ? mailbox.group(1) : value;
    }

    private static void collectHtml(JsonNode part, List<String> html, int depth) {
        if (html.size() > 1) return;
        if (depth > 12) {
            html.add(null);
            return;
        }
        if (!part.path("filename").asText("").isBlank() || headers(part, "Content-Disposition").stream()
                .anyMatch(value -> value.strip().toLowerCase(java.util.Locale.ROOT).startsWith("attachment"))) return;
        String mime = part.path("mimeType").asText("").toLowerCase(java.util.Locale.ROOT);
        if (mime.startsWith("multipart/")) {
            for (JsonNode child : part.path("parts")) collectHtml(child, html, depth + 1);
        } else if (mime.equals("text/html")) {
            html.add(decodeHtml(part));
        }
    }

    private static String decodeHtml(JsonNode part) {
        JsonNode body = part.path("body");
        JsonNode data = body.path("data");
        if (body.hasNonNull("attachmentId") || !data.isTextual() || data.textValue().isBlank()
                || data.textValue().length() > MAX_HTML_DATA) return null;
        var types = headers(part, "Content-Type");
        if (types.size() > 1) return null;
        String charset = "UTF-8";
        if (types.size() == 1) {
            var match = CHARSET.matcher(types.getFirst());
            if (match.find()) charset = match.group(1) != null ? match.group(1) : match.group(2);
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(data.textValue());
            String value = Charset.forName(charset).newDecoder().decode(ByteBuffer.wrap(decoded)).toString();
            return value.length() <= MAX_HTML_CHARS ? value : null;
        } catch (IllegalArgumentException | CharacterCodingException e) {
            return null;
        }
    }
}
