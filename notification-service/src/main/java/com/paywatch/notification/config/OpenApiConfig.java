package com.paywatch.notification.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI notificationOpenApi() {
        return new OpenAPI().info(new Info()
                .title("PayWatch notification-service")
                .description("Consumes transfers.completed from Kafka and keeps the resulting notifications (learning project)")
                .version("v1"));
    }
}
