package com.paywatch.gateway.config;

import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** Deliberately NOT a @Configuration class: it belongs to the load balancer's own child context. */
public class DnsServiceInstanceConfig {

    @Bean
    public ServiceInstanceListSupplier dnsServiceInstanceListSupplier(Environment env) {
        String serviceId = env.getProperty(LoadBalancerClientFactory.PROPERTY_NAME);
        int port = env.getProperty("gateway.dns.port", Integer.class, 8082);
        return new DnsServiceInstanceListSupplier(serviceId, port);
    }
}
