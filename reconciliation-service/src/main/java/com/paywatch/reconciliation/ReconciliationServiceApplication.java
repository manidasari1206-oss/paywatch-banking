package com.paywatch.reconciliation;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class ReconciliationServiceApplication {

    public static void main(String[] args) {
        // Run in UTC: the JVM default zone name (e.g. "Asia/Calcutta") can be rejected by newer Postgres images
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        SpringApplication.run(ReconciliationServiceApplication.class, args);
    }
}
