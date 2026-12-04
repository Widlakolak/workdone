package com.workdone.backend.joboffer.ingestion.rss;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;

@ConfigurationProperties("workdone.providers.rss")
public record RssProperties(
        boolean enabled,
        @DefaultValue("8s") Duration requestTimeout,
        @DefaultValue("2097152") int maxResponseBytes,
        List<RssSource> sources
) {
    public RssProperties {
        if (requestTimeout.toMillis() < 1 || requestTimeout.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("RSS request timeout must be between 1 ms and 60 s");
        }
        if (maxResponseBytes < 1 || maxResponseBytes > 8 * 1024 * 1024) {
            throw new IllegalArgumentException("RSS response limit must be between 1 byte and 8 MiB");
        }
        sources = sources == null ? List.of() : List.copyOf(sources);
        if (sources.size() > 8) throw new IllegalArgumentException("At most eight RSS sources are supported");
        var names = new HashSet<String>();
        for (var source : sources) {
            if (source.name() == null || !source.name().matches("[A-Za-z0-9][A-Za-z0-9 ._-]{0,63}")
                    || !names.add(source.name())) {
                throw new IllegalArgumentException("RSS source names must be unique, short labels");
            }
        }
    }

    public record RssSource(String name, String url, @DefaultValue("true") boolean enabled) {}
}
