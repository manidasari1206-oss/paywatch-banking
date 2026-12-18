package com.paywatch.gateway.config;

import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Asks DNS for the addresses behind a name on every request (the JVM keeps an answer for 5 s, see
 * ApiGatewayApplication) and gives each address to the round-robin balancer as one instance. Docker's DNS answers
 * with one address per container, so scaling a service up or down is seen within seconds.
 * The list is sorted: Docker rotates the order of its answers, a stable order is what makes round robin even.
 */
public class DnsServiceInstanceListSupplier implements ServiceInstanceListSupplier {

    private final String serviceId;
    private final int port;

    public DnsServiceInstanceListSupplier(String serviceId, int port) {
        this.serviceId = serviceId;
        this.port = port;
    }

    @Override
    public String getServiceId() {
        return serviceId;
    }

    @Override
    public Flux<List<ServiceInstance>> get() {
        return Mono.fromCallable(() -> InetAddress.getAllByName(serviceId))   // blocking call: not on the Netty thread
                .subscribeOn(Schedulers.boundedElastic())
                .map(addresses -> Arrays.stream(addresses)
                        .filter(a -> a instanceof Inet4Address)
                        .map(InetAddress::getHostAddress)
                        .sorted(Comparator.naturalOrder())
                        .<ServiceInstance>map(ip -> new DefaultServiceInstance(serviceId + "@" + ip, serviceId, ip, port, false))
                        .toList())
                .onErrorReturn(List.of())   // unknown name: no instance, the caller gets a 503
                .flux();
    }
}
