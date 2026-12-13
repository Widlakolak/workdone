package com.workdone.backend.ai.model;

import com.workdone.backend.ai.storage.AiAnalysisCacheStore.Key;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

record OfferAiContract(String task, String prompt, String normalization, String schema) {
    static final OfferAiContract CURRENT = new OfferAiContract(
            "listing-clarity", "prompt-v2", OfferAiInput.VERSION, "score-explanation-v1");

    Key key(OfferAiBudget.Policy policy, URI endpoint, String listing, String requestBody) {
        return key(policy, endpoint, listing, requestBody, null);
    }

    Key key(OfferAiBudget.Policy policy, URI endpoint, String listing, String requestBody, OfferAiAccess access) {
        String contract = String.join("/", task, prompt, normalization, schema);
        String route = access == null ? "direct-v1" : access.routing();
        if (policy.provider() == OfferAiClient.Id.OPENROUTER && access != null)
            route += "/" + access.executor() + "/" + access.responseProvider();
        String version = contract + "/transport-v2/" + hash(route);
        String input = hash(listing);
        String target = hash(endpoint.toASCIIString());
        // Validated identifiers cannot contain a newline. The sorted wire body also
        // covers the actual system message, output limits and provider-specific options.
        String scope = String.join("\n", policy.provider().name(), policy.account(), policy.model(), target);
        String payload = String.join("\n", input, hash(requestBody));
        // A normalization upgrade invalidates scores but must not replay the same POST.
        String previous = String.join("/", task, prompt, "listing-nfkc-v1", schema);
        return new Key(hash(String.join("\n", scope, version, payload)), input, target, version,
                hash(String.join("\n", scope, previous, payload)), hash(String.join("\n", scope, contract, payload)),
                policy.provider().name(), policy.account(), policy.model());
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
