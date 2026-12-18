package com.paywatch.banking.web;

import com.paywatch.banking.common.Money;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.dto.AccountResponse;
import com.paywatch.banking.dto.CreateAccountRequest;
import com.paywatch.banking.dto.CreateCustomerRequest;
import com.paywatch.banking.dto.CustomerResponse;
import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.security.AccessPolicy;
import com.paywatch.banking.service.AccountService;
import com.paywatch.banking.service.CustomerService;
import com.paywatch.banking.service.DepositService;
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
    private final DepositService deposits;
    private final AccessPolicy access;

    public CustomerController(CustomerService customers, AccountService accounts, DepositService deposits,
                              AccessPolicy access) {
        this.customers = customers;
        this.accounts = accounts;
        this.deposits = deposits;
        this.access = access;
    }

    /** ADMIN only. Creates the customer and their login in one transaction. */
    @PostMapping
    public ResponseEntity<CustomerResponse> create(@Valid @RequestBody CreateCustomerRequest request) {
        access.requireAdmin();
        CustomerResponse body = CustomerResponse.from(customers.create(request));
        return ResponseEntity.created(URI.create("/api/v1/customers/" + body.id())).body(body);
    }

    /** ADMIN only: paged list, by id. */
    @GetMapping
    public PageResponse<CustomerResponse> list(@RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "50") int size) {
        access.requireAdmin();
        return customers.list(page, size);
    }

    /** The customer itself or the admin: all accounts of one customer. */
    @GetMapping("/{id}/accounts")
    public List<AccountResponse> accountsOf(@PathVariable Long id) {
        access.requireCustomer(id);
        return accounts.forCustomer(id).stream().map(AccountResponse::from).toList();
    }

    @GetMapping("/{id}")
    public CustomerResponse get(@PathVariable Long id) {
        access.requireCustomer(id);
        return CustomerResponse.from(customers.get(id));
    }

    /**
     * Opens one more account for the customer (the customer itself or the admin). The account starts with balance 0.
     * Only the admin may add an initialDeposit; it goes through the normal cash-deposit ledger entry.
     */
    @PostMapping("/{id}/accounts")
    public ResponseEntity<AccountResponse> openAccount(@PathVariable Long id,
                                                       @Valid @RequestBody CreateAccountRequest request) {
        access.requireCustomer(id);
        boolean fund = request.initialDeposit() != null;
        if (fund) {
            access.requireAdmin();
            // check before the account exists, so a bad amount does not leave an empty account behind
            if (!Money.isValidAmount(request.initialDeposit())) {
                throw new BusinessRejectionException(RejectReason.INVALID_AMOUNT,
                        "initialDeposit must be positive with at most 2 decimals");
            }
        }
        Account opened = accounts.open(id, request.currency());
        if (fund) {
            deposits.deposit(opened.getAccountNumber(), request.initialDeposit(), "Opening deposit");
            opened = accounts.get(opened.getAccountNumber());
        }
        AccountResponse body = AccountResponse.from(opened);
        return ResponseEntity.created(URI.create("/api/v1/accounts/" + body.accountNumber())).body(body);
    }
}
