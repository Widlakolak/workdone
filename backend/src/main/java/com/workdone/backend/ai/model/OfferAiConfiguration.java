package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.ai.storage.AiAnalysisCacheStore;
import com.workdone.backend.joboffer.analysis.OfferScoringService;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.net.URI;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static com.workdone.backend.ai.model.OfferAiClient.Id.*;

@Configuration(proxyBeanMethods = false)
@Profile("offer-ai-experiment")
@EnableConfigurationProperties(OfferAiProperties.class)
public class OfferAiConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OfferAiConfiguration.class);

    private final OfferAiBudget budget;
    private final Clock clock;
    private final AiAnalysisCacheStore cache;

    OfferAiConfiguration(OfferAiBudget budget, Clock clock, AiAnalysisCacheStore cache) {
        this.budget = budget;
        this.clock = clock;
        this.cache = cache;
    }

    @Bean(destroyMethod = "close")
    CloseableHttpClient offerAiTransport() {
        var connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofSeconds(2))
                .setSocketTimeout(Timeout.ofSeconds(4))
                .build();
        var requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofSeconds(2))
                .setResponseTimeout(Timeout.ofSeconds(4))
                .setAuthenticationEnabled(false)
                .build();
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDefaultConnectionConfig(connectionConfig).build())
                .setDefaultRequestConfig(requestConfig)
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .disableCookieManagement()
                .build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "workdone.ai.offer-analysis.groq",
            name = {"enabled", "no-cost-confirmed"}, havingValue = "true")
    OfferAiClient groqOfferClient(OfferAiProperties properties,
            @Qualifier("offerAiTransport") CloseableHttpClient offerAiTransport,
                                  ObjectMapper mapper) {
        return client(GROQ, properties.groq(), offerAiTransport, mapper);
    }

    @Bean
    @ConditionalOnProperty(prefix = "workdone.ai.offer-analysis.openai",
            name = {"enabled", "no-cost-confirmed"}, havingValue = "true")
    OfferAiClient openaiOfferClient(OfferAiProperties properties,
            @Qualifier("offerAiTransport") CloseableHttpClient offerAiTransport,
                                    ObjectMapper mapper) {
        return client(OPENAI, properties.openai(), offerAiTransport, mapper);
    }

    @Bean
    @ConditionalOnProperty(prefix = "workdone.ai.offer-analysis.gemini",
            name = {"enabled", "no-cost-confirmed"}, havingValue = "true")
    OfferAiClient geminiOfferClient(OfferAiProperties properties,
            @Qualifier("offerAiTransport") CloseableHttpClient offerAiTransport,
                                    ObjectMapper mapper) {
        return client(GEMINI, properties.gemini(), offerAiTransport, mapper);
    }

    @Bean
    OfferScoringService offerScorer(OfferAiProperties properties, ObjectProvider<OfferAiClient> clients) {
        List<OfferAiClient> configured = clients.stream().filter(Objects::nonNull).toList();
        var order = order(properties);
        if (!validOrder(order)) {
            log.warn("Offer AI disabled: invalid provider order");
            return new OfferScoringService(List.of());
        }
        List<OfferAiClient> ordered = order.stream()
                .flatMap(id -> configured.stream().filter(client -> client.id() == id))
                .toList();
        return new OfferScoringService(ordered);
    }

    private OfferAiClient client(OfferAiClient.Id id, OfferAiProperties.Provider config,
                                 CloseableHttpClient transport, ObjectMapper mapper) {
        var policy = policy(id, config);
        if (policy == null || !validConnection(id, config)) {
            log.warn("Offer AI provider {} disabled: incomplete or invalid configuration", id);
            return null;
        }
        return new OfferAiClient(policy, baseUri(config.baseUrl()), config.apiKey(), transport, mapper, budget, clock, cache);
    }

    static List<OfferAiClient.Id> order(OfferAiProperties properties) {
        return properties.order().stream().map(OfferAiClient.Id::parse).toList();
    }

    static boolean validOrder(List<OfferAiClient.Id> order) {
        return !order.contains(null) && new HashSet<>(order).size() == order.size();
    }

    static OfferAiBudget.Policy policy(OfferAiClient.Id id, OfferAiProperties.Provider config) {
        if (config == null || !validModel(id, config.model())) return null;
        try {
            return OfferAiBudget.Policy.parse(id, config);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static boolean validModel(OfferAiClient.Id id, String model) {
        String pattern = id == GEMINI ? "[A-Za-z0-9._-]{1,120}" : "[A-Za-z0-9._:/-]{1,120}";
        return model != null && model.matches(pattern);
    }

    static boolean validConnection(OfferAiClient.Id id, OfferAiProperties.Provider config) {
        if (config == null || !validModel(id, config.model())) return false;
        URI base = baseUri(config.baseUrl());
        return base != null && config.apiKey() != null && config.apiKey().matches("[!-~]{1,1024}")
                && !config.model().equals(config.apiKey()) && !base.getPath().contains(config.apiKey());
    }

    private static URI baseUri(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return null;
        try {
            URI uri = URI.create(baseUrl);
            boolean loopback = "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
            if (uri.getHost() != null && ("https".equals(uri.getScheme()) || loopback)
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && uri.getPort() <= 65535) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // Configuration text may have been pasted with credentials.
        }
        return null;
    }
}
