package com.paywatch.banking.service;

import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.dto.CustomerResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import com.paywatch.banking.domain.AppUser;
import com.paywatch.banking.domain.Customer;
import com.paywatch.banking.domain.Role;
import com.paywatch.banking.repository.AppUserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import com.paywatch.banking.dto.CreateCustomerRequest;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.repository.CustomerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Service
public class CustomerService {

    private static final Logger log = LoggerFactory.getLogger(CustomerService.class);

    private final CustomerRepository customers;
    private final AppUserRepository users;
    private final PasswordEncoder encoder;

    public CustomerService(CustomerRepository customers, AppUserRepository users, PasswordEncoder encoder) {
        this.customers = customers;
        this.users = users;
        this.encoder = encoder;
    }

    @Transactional
    public Customer create(CreateCustomerRequest request) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        if (customers.existsByEmail(email)) {
            throw new BusinessRejectionException(RejectReason.EMAIL_ALREADY_REGISTERED,
                    "A customer with this email already exists");
        }
        Customer saved = customers.save(new Customer(request.fullName().trim(), email));
        // the login (username = email) is created in the same transaction: both exist or neither does
        users.save(new AppUser(email, encoder.encode(request.initialPassword()), Role.CUSTOMER, saved.getId()));
        // Log the id only, never name or email
        log.info("event=CUSTOMER_CREATED customerId={}", saved.getId());
        return saved;
    }

    /** Read-only: customers ordered by id, for the demo sign-in list. */
    @Transactional(readOnly = true)
    public PageResponse<CustomerResponse> list(int page, int size) {
        var paging = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("id"));
        return PageResponse.from(customers.findAll(paging).map(CustomerResponse::from));
    }

    @Transactional(readOnly = true)
    public Customer get(Long id) {
        return customers.findById(id).orElseThrow(() ->
                new BusinessRejectionException(RejectReason.CUSTOMER_NOT_FOUND, "Customer " + id + " not found"));
    }
}
