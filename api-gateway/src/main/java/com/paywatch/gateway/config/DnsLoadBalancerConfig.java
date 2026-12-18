package com.paywatch.gateway.config;

import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClient;
import org.springframework.context.annotation.Configuration;

/**
 * Container mode only (the route uri is lb://notification-service). The name notification-service is a Docker
 * DNS name that answers with the address of EVERY running replica, see DnsServiceInstanceListSupplier.
 * In host-run mode the route uses a plain http:// uri and this is never used.
 */
@Configuration
@LoadBalancerClient(name = "notification-service", configuration = DnsServiceInstanceConfig.class)
public class DnsLoadBalancerConfig {
}
