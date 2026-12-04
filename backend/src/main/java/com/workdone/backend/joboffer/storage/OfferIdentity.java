package com.workdone.backend.joboffer.storage;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public record OfferIdentity(String canonicalUrl, String namespace, String externalId) {

    public static String manualCanonicalUrl(String url) {
        if (url == null || url.codePoints().anyMatch(Character::isISOControl)) return null;
        var identity = of(url, null, null);
        if (identity == null) return null;
        String host = URI.create(identity.canonicalUrl()).getHost();
        if (!host.startsWith("[")) {
            String name = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
            if (name.length() > 253) return null;
            for (String label : name.split("\\.")) {
                if (label.length() > 63) return null;
            }
        }
        return identity.canonicalUrl();
    }

    static OfferIdentity of(String url, String source, String externalId) {
        if (url == null || url.length() > 2000 || url.getBytes(StandardCharsets.UTF_8).length > 2000) return null;
        try {
            URI uri = URI.create(url);
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() > 65535) return null;
            if (uri.getScheme() == null) return null;
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("https") && !scheme.equals("http")) return null;
            String host = uri.getHost();
            String authority = uri.getRawAuthority();
            String port = authority.substring(host.length());
            if (port.equals(":")) return null;
            String canonical = scheme + "://" + host.toLowerCase(Locale.ROOT) + port
                    + url.substring(uri.getScheme().length() + 3 + authority.length());
            String namespace = namespace(source);
            String id = namespace != null && externalId != null && !externalId.isBlank() && externalId.length() <= 255
                    ? externalId : null;
            return new OfferIdentity(canonical, namespace, id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String namespace(String source) {
        return source == null || source.isBlank() ? null : source.strip().toLowerCase(Locale.ROOT);
    }
}
