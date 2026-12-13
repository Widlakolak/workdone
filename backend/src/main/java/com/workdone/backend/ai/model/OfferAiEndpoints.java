package com.workdone.backend.ai.model;

import com.workdone.backend.ai.model.OfferAiClient.Id;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Tests inject a loopback-only contract. No URL override or test switch in production. */
class OfferAiEndpoints extends SystemDefaultDnsResolver {
    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        var addresses = super.resolve(host);
        for (var address : addresses)
            if (!publicAddress(address)) throw new UnknownHostException("Non-public AI endpoint");
        return addresses;
    }

    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isSiteLocalAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) return (bytes[0] & 0xe0) == 0x20; // IPv6 global unicast
        int first = Byte.toUnsignedInt(bytes[0]);
        return first > 0 && first < 224 && !(first == 100 && (bytes[1] & 0xc0) == 64);
    }

    static String base(Id id) {
        return switch (id) {
            case GROQ -> "https://api.groq.com/openai/v1";
            case GEMINI -> "https://generativelanguage.googleapis.com/v1beta";
            case OPENAI -> "https://api.openai.com/v1";
            case OPENROUTER -> "https://openrouter.ai/api/v1";
        };
    }

    boolean permits(Id id, String baseUrl) {
        // Routing and BYOK controls for the free tier have not passed acceptance.
        return id != Id.OPENROUTER && base(id).equals(baseUrl);
    }
}
