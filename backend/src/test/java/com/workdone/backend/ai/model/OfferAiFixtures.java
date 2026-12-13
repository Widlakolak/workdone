package com.workdone.backend.ai.model;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Instant;

final class OfferAiFixtures {
    private OfferAiFixtures() {}

    static final OfferAiEndpoints LOOPBACK = new OfferAiEndpoints() {
        @Override boolean permits(OfferAiClient.Id id, String url) {
            return url != null && url.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}(/[a-z]+)?");
        }

        @Override public InetAddress[] resolve(String host) throws UnknownHostException {
            if (!"127.0.0.1".equals(host)) throw new UnknownHostException();
            return new InetAddress[]{InetAddress.getByName(host)};
        }
    };

    static OfferAiAccess direct(Instant now) {
        return new OfferAiAccess(now.minusSeconds(1), now.plusSeconds(86400), true, true, "direct-v1", null, null);
    }
}
