package com.paywatch.banking.web;

import com.paywatch.banking.dto.AccountResponse;
import com.paywatch.banking.dto.CreateAccountRequest;
import com.paywatch.banking.dto.CreateCustomerRequest;
import com.paywatch.banking.dto.CustomerResponse;
import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.service.AccountService;
import com.paywatch.banking.service.CustomerService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/v1/customers")
public class CustomerController {

    private final CustomerService customers;
    private final AccountService accounts;

    public CustomerController(CustomerService customers, AccountService accounts) {
        this.customers = customers;
        this.accounts = accounts;
    }

    @PostMapping
    public ResponseEntity<CustomerResponse> create(@Valid @RequestBody CreateCustomerRequest request) {
        CustomerResponse body = CustomerResponse.from(customers.create(request));
        return ResponseEntity.created(URI.create("/api/v1/customers/" + body.id())).body(body);
    }

    /** Read-only list (paged, by id) for the web UI. */
    @GetMapping
    public PageResponse<CustomerResponse> list(@RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "50") int size) {
        return customers.list(page, size);
    }

    /** Read-only: the accounts of one customer. */
    @GetMapping("/{id}/accounts")
    public List<AccountResponse> accountsOf(@PathVariable Long id) {
        return accounts.forCustomer(id).stream().map(AccountResponse::from).toList();
    }

    @GetMapping("/{id}")
    public CustomerResponse get(@PathVariable Long id) {
        return CustomerResponse.from(customers.get(id));
    }

    @PostMapping("/{id}/accounts")
    public ResponseEntity<AccountResponse> openAccount(@PathVariable Long id,
                                                       @Valid @RequestBody CreateAccountRequest request) {
        AccountResponse body = AccountResponse.from(accounts.open(id, request.currency()));
        return ResponseEntity.created(URI.create("/api/v1/accounts/" + body.accountNumber())).body(body);
    }
}
