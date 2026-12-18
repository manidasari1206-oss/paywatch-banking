package com.paywatch.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import java.security.Security;
import java.util.TimeZone;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ApiGatewayApplication {

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        // The JVM remembers DNS answers for 30 s by default. With replicas behind one Docker name that would hide
        // a new or removed container for too long, so remember for 5 s only.
        Security.setProperty("networkaddress.cache.ttl", "5");
        SpringApplication.run(ApiGatewayApplication.class, args);
    }
}
