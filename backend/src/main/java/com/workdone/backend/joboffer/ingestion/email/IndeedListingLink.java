package com.workdone.backend.joboffer.ingestion.email;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** Only public listing identities from recognized Indeed links; never resolves redirects. */
final class IndeedListingLink {

    private static final Pattern JOB_KEY = Pattern.compile("[0-9a-fA-F]{16}");

    private IndeedListingLink() {}

    static String jobKey(String link) {
        if (link == null || link.length() > 8192) return null;
        try {
            var uri = URI.create(link);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"pl.indeed.com".equalsIgnoreCase(uri.getHost())
                    || uri.getRawUserInfo() != null || uri.getPort() != -1) return null;
            if (!"/rc/clk/dl".equals(uri.getRawPath()) && !"/viewjob".equals(uri.getRawPath())) return null;
            if (uri.getRawQuery() == null) return null;
            String key = null;
            for (String part : uri.getRawQuery().split("&", -1)) {
                int equals = part.indexOf('=');
                String name = equals < 0 ? part : part.substring(0, equals);
                // Reject ambiguous encoded parameter names rather than interpret them.
                if (name.contains("%")) return null;
                if (!"jk".equals(name)) continue;
                if (key != null || equals < 0) return null;
                key = part.substring(equals + 1);
                if (!JOB_KEY.matcher(key).matches()) return null;
            }
            return key == null ? null : key.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String canonicalUrl(String jobKey) {
        return "https://pl.indeed.com/viewjob?jk=" + jobKey;
    }
}
