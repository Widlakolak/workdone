package com.workdone.backend.common.util;

import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class RestClientConfig {

    @Bean("workDoneRestClientBuilder")
    RestClient.Builder workDoneRestClientBuilder() {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(6_000);
        requestFactory.setReadTimeout(12_000);
        return RestClient.builder().requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.USER_AGENT, "WorkDone-Bot/1.0");
    }

    @Bean(destroyMethod = "close")
    CloseableHttpClient jobProviderHttpClient() {
        var connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofSeconds(5))
                .setSocketTimeout(Timeout.ofSeconds(10))
                .build();
        var requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofSeconds(2))
                .setResponseTimeout(Timeout.ofSeconds(10))
                .setAuthenticationEnabled(false)
                .build();
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setMaxConnTotal(4).setMaxConnPerRoute(2)
                        .setDefaultConnectionConfig(connectionConfig).build())
                .setDefaultRequestConfig(requestConfig)
                .setUserAgent("WorkDone-Bot/1.0")
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .disableCookieManagement()
                .build();
    }

    @Bean("jobProviderRestClientBuilder")
    RestClient.Builder jobProviderRestClientBuilder(
            @Qualifier("jobProviderHttpClient") CloseableHttpClient httpClient) {
        return RestClient.builder()
                .requestFactory(new HttpComponentsClientHttpRequestFactory(httpClient))
                .defaultStatusHandler(status -> !status.is2xxSuccessful(), (request, response) -> {
                    // Recording the status does not require the remote error payload.
                    throw ProviderCallExecutor.RequestFailure.http(
                            response.getStatusCode().value(), response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
                });
    }
}
