package com.paywatch.banking.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

/** Chart-of-accounts entry. Seeded by Flyway, read-only for the application. */
@Entity
@Immutable
@Table(name = "gl_accounts")
public class GlAccount {

    @Id
    private Long id;

    private String code;
    private String name;
    private String type;

    protected GlAccount() {
    }

    public Long getId() { return id; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getType() { return type; }
}
