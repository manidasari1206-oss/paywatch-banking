package com.paywatch.banking.web;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.dto.AccountPublicResponse;
import com.paywatch.banking.dto.AccountResponse;
import com.paywatch.banking.dto.DepositRequest;
import com.paywatch.banking.dto.DepositResponse;
import com.paywatch.banking.dto.PageResponse;
import com.paywatch.banking.dto.StatementLineDto;
import com.paywatch.banking.security.AccessPolicy;
import com.paywatch.banking.service.AccountService;
import com.paywatch.banking.service.CustomerService;
import com.paywatch.banking.service.DepositService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/accounts/{accountNumber}")
public class AccountController {

    private static final String ACCOUNT_NUMBER = "[A-Za-z0-9-]{1,20}";

    private final AccountService accounts;
    private final CustomerService customers;
    private final DepositService deposits;
    private final AccessPolicy access;

    public AccountController(AccountService accounts, CustomerService customers, DepositService deposits,
                             AccessPolicy access) {
        this.accounts = accounts;
        this.customers = customers;
        this.deposits = deposits;
        this.access = access;
    }

    /**
     * The owner and the admin get the full account. Any other signed-in user gets the minimal view (no balance),
     * enough to check that a recipient exists. An unknown account is 404 for everybody.
     */
    @GetMapping
    public Object get(@PathVariable @Pattern(regexp = ACCOUNT_NUMBER) String accountNumber) {
        Account account = accounts.get(accountNumber);
        if (access.ownsOrAdmin(account)) {
            return AccountResponse.from(account);
        }
        return new AccountPublicResponse(account.getAccountNumber(),
                customers.get(account.getCustomerId()).getFullName(), account.getCurrency());
    }

    /** ADMIN only: a customer must not be able to create money for themselves. */
    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public DepositResponse deposit(@PathVariable @Pattern(regexp = ACCOUNT_NUMBER) String accountNumber,
                                   @Valid @RequestBody DepositRequest request) {
        access.requireAdmin();
        return deposits.deposit(accountNumber, request.amount(), request.note());
    }

    @GetMapping("/statement")
    public PageResponse<StatementLineDto> statement(
            @PathVariable @Pattern(regexp = ACCOUNT_NUMBER) String accountNumber,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        access.requireAccount(accounts.get(accountNumber));
        return accounts.statement(accountNumber, page, size);
    }
}
