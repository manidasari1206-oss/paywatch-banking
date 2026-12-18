package com.paywatch.banking.repository;

import com.paywatch.banking.domain.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByUsername(String username);

    boolean existsByUsername(String username);

    /** Customers that have no login yet (used by the demo-user seeder). */
    @Query("select c.id, c.email from Customer c where c.id not in (select u.customerId from AppUser u where u.customerId is not null) order by c.id")
    List<Object[]> customersWithoutLogin();
}
