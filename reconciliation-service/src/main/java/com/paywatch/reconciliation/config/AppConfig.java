package com.paywatch.reconciliation.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

import java.time.Clock;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(ReconProperties.class)
public class AppConfig {
//
//    /** RestClient for banking-service with hard timeouts: a hanging banking-service must fail the run, not freeze it. */
    @Bean
    public RestClient bankingRestClient(RestClient.Builder builder, ReconProperties props) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.banking().connectTimeoutMs());
        factory.setReadTimeout(props.banking().readTimeoutMs());
        return builder.baseUrl(props.banking().baseUrl()).requestFactory(factory).build();
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public OpenAPI reconciliationOpenApi() {
        return new OpenAPI().info(new Info()
                .title("PayWatch reconciliation-service")
                .description("Compares banking-service's transfers and ledger with the Kafka events (learning project)")
                .version("v1"));
    }
}
